const { app, BrowserWindow, globalShortcut, Tray, Menu, clipboard, ipcMain, nativeImage } = require('electron');
const WebSocket = require('ws');
const path = require('path');
const { exec } = require('child_process');

let mainWindow;
let tray;
let ws;
let isServerConnected = false;
let isAndroidOnline = false;
let reconnectTimer = null;
let heartbeatTimer = null;
let connectionTimeout = null;
let registrationTimeout = null;

const SERVER_URL = 'ws://8.140.215.141:8765';
const CONNECTION_TIMEOUT = 10000;

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 420,
    height: 400,
    webPreferences: {
      nodeIntegration: true,
      contextIsolation: false
    },
    show: true,
    resizable: false
  });

  mainWindow.loadFile('index.html');
  
  mainWindow.on('close', (event) => {
    if (!app.isQuitting) {
      event.preventDefault();
      mainWindow.hide();
    }
  });
}

function createTray() {
  const icon = nativeImage.createFromBuffer(Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAYAAAAf8/9hAAAAH0lEQVQ4y2NkYGD4z0ABYBw1YNSAUQNGDRg1YKgbAABxKAH/q8XHSQAAAABJRU5ErkJggg==',
    'base64'
  ));
  
  tray = new Tray(icon);
  
  const contextMenu = Menu.buildFromTemplate([
    { label: '显示窗口', click: () => mainWindow.show() },
    { label: '重新连接', click: () => reconnect() },
    { type: 'separator' },
    { label: '退出', click: () => quitApp() }
  ]);
  
  tray.setToolTip('远程输入');
  tray.setContextMenu(contextMenu);
  tray.on('click', () => mainWindow.show());
}

function clearAllTimers() {
  if (heartbeatTimer) {
    clearInterval(heartbeatTimer);
    heartbeatTimer = null;
  }
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
  if (connectionTimeout) {
    clearTimeout(connectionTimeout);
    connectionTimeout = null;
  }
  if (registrationTimeout) {
    clearTimeout(registrationTimeout);
    registrationTimeout = null;
  }
}

function updateStatus(serverConnected, androidOnline) {
  isServerConnected = serverConnected;
  isAndroidOnline = androidOnline;
  
  console.log(`状态: 服务器=${serverConnected}, Android=${androidOnline}`);
  
  if (mainWindow && mainWindow.webContents) {
    mainWindow.webContents.send('connection-status', serverConnected);
    mainWindow.webContents.send('android-status', androidOnline);
  }
}

function reconnect() {
  console.log('重连');
  
  // 如果已经有重连任务，先清除
  clearAllTimers();
  
  if (ws) {
    try {
      ws.terminate();
    } catch (e) {}
    ws = null;
  }
  
  updateStatus(false, false);
  
  // 使用跟踪的定时器，避免重复连接
  reconnectTimer = setTimeout(() => {
    reconnectTimer = null;
    connectToServer();
  }, 500);
}

function connectToServer() {
  if (ws && ws.readyState === WebSocket.OPEN) {
    return;
  }
  
  clearAllTimers();
  
  if (ws) {
    try {
      ws.terminate();
    } catch (e) {}
    ws = null;
  }
  
  console.log('连接:', SERVER_URL);
  updateStatus(false, false);
  
  try {
    ws = new WebSocket(SERVER_URL);
  } catch (e) {
    console.error('创建失败:', e);
    scheduleReconnect();
    return;
  }
  
  connectionTimeout = setTimeout(() => {
    console.error('超时');
    clearAllTimers();  // ✅ 清理所有定时器
    if (ws) {
      try {
        ws.terminate();
      } catch (e) {}
      ws = null;
    }
    scheduleReconnect();
  }, CONNECTION_TIMEOUT);
  
  ws.on('open', () => {
    console.log('已打开');
    
    if (connectionTimeout) {
      clearTimeout(connectionTimeout);
      connectionTimeout = null;
    }
    
    try {
      ws.send(JSON.stringify({ type: 'register', client: 'pc' }), (err) => {
        if (err) {
          console.error('注册消息发送失败:', err);
          clearAllTimers();
          updateStatus(false, false);
          if (ws) {
            try {
              ws.terminate();
            } catch (e) {}
            ws = null;
          }
          scheduleReconnect();
        } else {
          console.log('注册消息已发送，等待服务器确认');
          
          // 设置注册超时（5秒）
          registrationTimeout = setTimeout(() => {
            console.error('注册超时，未收到服务器确认');
            clearAllTimers();
            updateStatus(false, false);
            if (ws) {
              try {
                ws.terminate();
              } catch (e) {}
              ws = null;
            }
            scheduleReconnect();
          }, 5000);
        }
      });
    } catch (e) {
      console.error('注册失败:', e);
      clearAllTimers();
      updateStatus(false, false);
      if (ws) {
        try {
          ws.terminate();
        } catch (e) {}
        ws = null;
      }
      scheduleReconnect();
      return;
    }
  });
  
  ws.on('message', (message) => {
    try {
      const data = JSON.parse(message.toString());
      console.log('收到:', data.type);
      
      switch (data.type) {
        case 'registered':
          console.log('注册成功, Android:', data.android_online);
          
          // 清除注册超时
          if (registrationTimeout) {
            clearTimeout(registrationTimeout);
            registrationTimeout = null;
          }
          
          updateStatus(true, data.android_online || false);
          
          // 注册成功后启动心跳
          if (heartbeatTimer) {
            clearInterval(heartbeatTimer);
          }
          heartbeatTimer = setInterval(() => {
            if (ws && ws.readyState === WebSocket.OPEN) {
              try {
                ws.ping();
              } catch (e) {
                console.error('Ping失败:', e);
                clearAllTimers();
                updateStatus(false, false);
                if (ws) {
                  try {
                    ws.terminate();
                  } catch (e) {}
                  ws = null;
                }
                scheduleReconnect();
              }
            }
          }, 15000);
          break;
          
        case 'android_status':
          console.log('Android:', data.online);
          updateStatus(isServerConnected, data.online);
          break;
          
        case 'text':
          simulateTyping(data.content);
          if (mainWindow && mainWindow.webContents) {
            mainWindow.webContents.send('received-text', data.content);
          }
          break;
      }
    } catch (e) {
      console.error('解析失败:', e);
    }
  });
  
  ws.on('close', (code) => {
    console.log('关闭:', code);
    updateStatus(false, false);
    clearAllTimers();
    scheduleReconnect();
  });
  
  ws.on('error', (err) => {
    console.error('错误:', err.message);
    // error 后会触发 close，在 close 中处理状态更新和重连
  });
}

function scheduleReconnect() {
  if (reconnectTimer || app.isQuitting) return;
  
  console.log('2秒后重连');
  reconnectTimer = setTimeout(() => {
    reconnectTimer = null;
    connectToServer();
  }, 2000);
}

function simulateTyping(text) {
  clipboard.writeText(text);
  
  setTimeout(() => {
    if (process.platform === 'darwin') {
      exec(`osascript -e 'tell application "System Events" to keystroke "v" using command down'`, (error) => {
        if (error) console.error('粘贴失败:', error);
      });
    } else if (process.platform === 'win32') {
      const scriptPath = path.join(__dirname, 'paste-win.ps1');
      exec(`powershell -ExecutionPolicy Bypass -File "${scriptPath}"`, (error) => {
        if (error) console.error('粘贴失败:', error);
      });
    }
  }, 100);
}

function registerShortcut() {
  const shortcut = process.platform === 'darwin' ? 'Command+Shift+I' : 'Ctrl+Shift+I';
  
  const success = globalShortcut.register(shortcut, () => {
    console.log('快捷键');
    
    if (isServerConnected && ws && ws.readyState === WebSocket.OPEN) {
      try {
        ws.send(JSON.stringify({ type: 'wake' }), (err) => {
          if (err) {
            console.error('唤醒消息发送失败:', err);
            clearAllTimers();  // ✅ 清理所有定时器
            updateStatus(false, false);
            if (ws) {
              try {
                ws.terminate();
              } catch (e) {}
              ws = null;
            }
            scheduleReconnect();
          } else {
            console.log('唤醒消息已发送');
            if (mainWindow && mainWindow.webContents) {
              mainWindow.webContents.send('shortcut-triggered');
            }
          }
        });
      } catch (e) {
        console.error('发送唤醒异常:', e);
        clearAllTimers();  // ✅ 清理所有定时器
        updateStatus(false, false);
        if (ws) {
          try {
            ws.terminate();
          } catch (e) {}
          ws = null;
        }
        scheduleReconnect();
      }
    } else {
      console.log('未连接，重连');
      reconnect();
      mainWindow.show();
    }
  });
  
  if (success) {
    console.log('快捷键:', shortcut);
  }
}

function quitApp() {
  app.isQuitting = true;
  clearAllTimers();
  if (ws) {
    try {
      ws.close();
    } catch (e) {}
  }
  globalShortcut.unregisterAll();
  app.quit();
}

ipcMain.on('quit-app', () => quitApp());
ipcMain.on('reconnect', () => reconnect());

app.whenReady().then(() => {
  createWindow();
  createTray();
  connectToServer();
  registerShortcut();
  
  mainWindow.webContents.on('did-finish-load', () => {
    mainWindow.webContents.send('server-info', { url: SERVER_URL });
  });
});

app.on('will-quit', () => {
  globalShortcut.unregisterAll();
  clearAllTimers();
  if (ws) {
    try {
      ws.close();
    } catch (e) {}
  }
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') {
    app.quit();
  }
});

app.on('activate', () => {
  if (BrowserWindow.getAllWindows().length === 0) {
    createWindow();
  } else {
    mainWindow.show();
  }
});
