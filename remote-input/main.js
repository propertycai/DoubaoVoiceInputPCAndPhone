const { app, BrowserWindow, globalShortcut, Tray, Menu, clipboard, ipcMain, nativeImage } = require('electron');
const WebSocket = require('ws');
const os = require('os');
const { exec } = require('child_process');

let mainWindow;
let tray;
let ws;
let isConnected = false;
let reconnectTimer = null;
let heartbeatTimer = null;
let clientId = null;
let deviceName = os.hostname() || 'Unknown';
let androidList = [];

const SERVER_URL = 'ws://8.140.215.141:8765';
const HEARTBEAT_INTERVAL = 15000;

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 480,
    height: 520,
    webPreferences: {
      nodeIntegration: true,
      contextIsolation: false
    },
    show: true,
    resizable: false,
    backgroundColor: '#667eea'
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

function clearTimers() {
  if (heartbeatTimer) {
    clearInterval(heartbeatTimer);
    heartbeatTimer = null;
  }
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
}

function startHeartbeat() {
  clearTimers();
  
  heartbeatTimer = setInterval(() => {
    if (ws && ws.readyState === WebSocket.OPEN) {
      try {
        // 发送 ping 保持连接
        ws.send(JSON.stringify({ type: 'ping' }));
      } catch (e) {
        console.error('发送心跳失败:', e);
      }
    }
  }, HEARTBEAT_INTERVAL);
}

function reconnect() {
  console.log('重新连接...');
  clearTimers();
  
  if (ws) {
    try {
      ws.terminate();
    } catch (e) {}
    ws = null;
  }
  
  isConnected = false;
  updateUI();
  
  connectToServer();
}

function scheduleReconnect() {
  clearTimers();
  
  if (!app.isQuitting) {
    console.log('2秒后自动重连...');
    reconnectTimer = setTimeout(() => {
      reconnectTimer = null;
      connectToServer();
    }, 2000);
  }
}

function connectToServer() {
  if (ws && (ws.readyState === WebSocket.CONNECTING || ws.readyState === WebSocket.OPEN)) {
    console.log('已有活跃连接');
    return;
  }
  
  clearTimers();
  
  if (ws) {
    try {
      ws.terminate();
    } catch (e) {}
    ws = null;
  }
  
  console.log('正在连接服务器:', SERVER_URL);
  
  try {
    ws = new WebSocket(SERVER_URL, {
      handshakeTimeout: 10000
    });
  } catch (e) {
    console.error('创建 WebSocket 失败:', e);
    scheduleReconnect();
    return;
  }
  
  ws.on('open', () => {
    console.log('WebSocket 已连接，注册为 PC 客户端');
    
    try {
      ws.send(JSON.stringify({ 
        type: 'register', 
        client: 'pc',
        clientId: clientId,
        name: deviceName
      }));
    } catch (e) {
      console.error('发送注册消息失败:', e);
      scheduleReconnect();
      return;
    }
    
    startHeartbeat();
  });
  
  ws.on('message', (message) => {
    try {
      const data = JSON.parse(message.toString());
      console.log('收到消息:', data.type);
      
      switch (data.type) {
        case 'registered':
          isConnected = true;
          clientId = data.clientId;
          console.log('注册成功, clientId:', clientId);
          
          // 解析 Android 列表
          if (data.androids) {
            androidList = data.androids;
            updateAndroidUI();
          }
          
          updateUI();
          break;
          
        case 'android_list':
          // 更新 Android 列表
          if (data.androids) {
            androidList = data.androids;
            updateAndroidUI();
          }
          break;
          
        case 'text':
          simulateTyping(data.content);
          break;
          
        case 'pong':
          // 收到心跳响应
          break;
          
        case 'error':
          console.error('服务器错误:', data.message);
          break;
      }
    } catch (e) {
      console.error('解析消息失败:', e);
    }
  });
  
  ws.on('pong', () => {
    console.log('收到 pong');
  });
  
  ws.on('close', (code, reason) => {
    console.log('连接断开:', code, reason.toString());
    
    // 只有在真正断开时才更新UI和重连
    if (isConnected) {
      isConnected = false;
      updateUI();
      clearTimers();
      scheduleReconnect();
    }
  });
  
  ws.on('error', (err) => {
    console.error('WebSocket 错误:', err.message);
    // 不要在error事件中更新UI，等close事件处理
  });
}

function updateUI() {
  if (mainWindow && !mainWindow.isDestroyed() && mainWindow.webContents) {
    mainWindow.webContents.send('connection-status', isConnected);
  }
}

function updateAndroidUI() {
  if (mainWindow && !mainWindow.isDestroyed() && mainWindow.webContents) {
    mainWindow.webContents.send('android-list', androidList);
  }
}

function simulateTyping(text) {
  clipboard.writeText(text);
  
  if (mainWindow && !mainWindow.isDestroyed() && mainWindow.webContents) {
    mainWindow.webContents.send('received-text', text);
  }
  
  setTimeout(() => {
    if (process.platform === 'darwin') {
      exec(`osascript -e 'tell application "System Events" to keystroke "v" using command down'`, (error) => {
        if (error) {
          console.error('粘贴失败:', error);
        } else {
          console.log('Mac粘贴成功');
        }
      });
    } else if (process.platform === 'win32') {
      const scriptPath = require('path').join(__dirname, 'paste-win.ps1');
      exec(`powershell -WindowStyle Hidden -ExecutionPolicy Bypass -File "${scriptPath}"`, (error, stdout, stderr) => {
        if (error) {
          console.error('Windows粘贴失败:', error);
          console.error('stderr:', stderr);
          // 尝试备用方法
          exec(`powershell -Command "Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait('^v')"`, (err2) => {
            if (err2) {
              console.error('备用粘贴方法也失败:', err2);
            } else {
              console.log('Windows备用粘贴成功');
            }
          });
        } else {
          console.log('Windows粘贴成功');
        }
      });
    }
  }, 150);
}

function registerShortcut() {
  const shortcut = process.platform === 'darwin' ? 'Command+Shift+I' : 'Ctrl+Shift+I';
  
  const success = globalShortcut.register(shortcut, () => {
    console.log(`快捷键触发: ${shortcut}`);
    
    if (isConnected && ws && ws.readyState === WebSocket.OPEN) {
      try {
        ws.send(JSON.stringify({ type: 'wake' }));
        if (mainWindow && !mainWindow.isDestroyed() && mainWindow.webContents) {
          mainWindow.webContents.send('shortcut-triggered');
        }
      } catch (e) {
        console.error('发送唤醒消息失败:', e);
        reconnect();
      }
    } else {
      console.log('未连接，尝试重连');
      reconnect();
      if (mainWindow && !mainWindow.isDestroyed()) {
        mainWindow.show();
      }
    }
  });
  
  if (!success) {
    console.error('快捷键注册失败');
  } else {
    console.log(`快捷键已注册: ${shortcut}`);
  }
}

function quitApp() {
  app.isQuitting = true;
  clearTimers();
  if (ws) {
    try {
      ws.close();
    } catch (e) {}
  }
  globalShortcut.unregisterAll();
  app.quit();
}

ipcMain.on('quit-app', () => {
  quitApp();
});

ipcMain.on('reconnect', () => {
  reconnect();
});

ipcMain.on('restart-app', () => {
  app.relaunch();
  quitApp();
});

app.whenReady().then(() => {
  createWindow();
  createTray();
  connectToServer();
  registerShortcut();
  
  mainWindow.webContents.on('did-finish-load', () => {
    if (mainWindow && !mainWindow.isDestroyed() && mainWindow.webContents) {
      mainWindow.webContents.send('server-info', { url: SERVER_URL });
    }
  });
});

app.on('will-quit', () => {
  globalShortcut.unregisterAll();
  clearTimers();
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
