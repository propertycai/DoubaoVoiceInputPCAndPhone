const { app, BrowserWindow, globalShortcut, Tray, Menu, clipboard, ipcMain, nativeImage } = require('electron');
const WebSocket = require('ws');
const path = require('path');
const { exec } = require('child_process');

let mainWindow;
let tray;
let ws;
let isConnected = false;
let reconnectTimer = null;
let heartbeatTimer = null;
let heartbeatCheckTimer = null;
let lastPongTime = 0;

const SERVER_URL = 'ws://8.140.215.141:8765';
const HEARTBEAT_INTERVAL = 15000; // 15秒发送一次心跳
const HEARTBEAT_TIMEOUT = 30000;  // 30秒没收到pong就认为断线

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

function clearTimers() {
  if (heartbeatTimer) {
    clearInterval(heartbeatTimer);
    heartbeatTimer = null;
  }
  if (heartbeatCheckTimer) {
    clearInterval(heartbeatCheckTimer);
    heartbeatCheckTimer = null;
  }
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
}

function startHeartbeat() {
  clearTimers();
  
  lastPongTime = Date.now();
  
  // 每15秒发送一次ping
  heartbeatTimer = setInterval(() => {
    if (ws && ws.readyState === WebSocket.OPEN) {
      try {
        ws.ping();
        console.log('发送 ping');
      } catch (e) {
        console.error('发送 ping 失败:', e);
      }
    }
  }, HEARTBEAT_INTERVAL);
  
  // 每10秒检查一次是否收到pong
  heartbeatCheckTimer = setInterval(() => {
    const now = Date.now();
    if (now - lastPongTime > HEARTBEAT_TIMEOUT) {
      console.error('心跳超时，连接可能已断开');
      reconnect();
    }
  }, 10000);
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
  // 防止重复连接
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
    isConnected = true;
    updateUI();
    
    // 立即注册
    try {
      ws.send(JSON.stringify({ type: 'register', client: 'pc' }));
      console.log('已发送注册消息');
    } catch (e) {
      console.error('发送注册消息失败:', e);
      scheduleReconnect();
      return;
    }
    
    // 启动心跳
    startHeartbeat();
  });
  
  ws.on('message', (message) => {
    try {
      const data = JSON.parse(message.toString());
      console.log('收到消息:', data.type);
      
      switch (data.type) {
        case 'registered':
          console.log('注册成功');
          break;
          
        case 'android_status':
          if (mainWindow && mainWindow.webContents) {
            mainWindow.webContents.send('android-status', data.online);
          }
          break;
          
        case 'text':
          simulateTyping(data.content);
          if (mainWindow && mainWindow.webContents) {
            mainWindow.webContents.send('received-text', data.content);
          }
          break;
          
        case 'error':
          console.error('服务器错误:', data.message);
          if (mainWindow && mainWindow.webContents) {
            mainWindow.webContents.send('server-error', data.message);
          }
          break;
      }
    } catch (e) {
      console.error('解析消息失败:', e);
    }
  });
  
  ws.on('ping', () => {
    console.log('收到服务器 ping');
    lastPongTime = Date.now();
  });
  
  ws.on('pong', () => {
    console.log('收到 pong');
    lastPongTime = Date.now();
  });
  
  ws.on('close', (code, reason) => {
    console.log('连接断开:', code, reason.toString());
    isConnected = false;
    updateUI();
    clearTimers();
    scheduleReconnect();
  });
  
  ws.on('error', (err) => {
    console.error('WebSocket 错误:', err.message);
    isConnected = false;
    updateUI();
    clearTimers();
  });
}

function updateUI() {
  if (mainWindow && mainWindow.webContents) {
    mainWindow.webContents.send('connection-status', isConnected);
  }
}

function simulateTyping(text) {
  clipboard.writeText(text);
  
  setTimeout(() => {
    if (process.platform === 'darwin') {
      // macOS: 使用 AppleScript
      exec(`osascript -e 'tell application "System Events" to keystroke "v" using command down'`, (error) => {
        if (error) {
          console.error('粘贴失败:', error);
        }
      });
    } else if (process.platform === 'win32') {
      // Windows: 使用 PowerShell 脚本
      const scriptPath = path.join(__dirname, 'paste-win.ps1');
      exec(`powershell -ExecutionPolicy Bypass -File "${scriptPath}"`, (error) => {
        if (error) {
          console.error('粘贴失败:', error);
        }
      });
    } else {
      // Linux: 使用 xdotool
      exec('xdotool key ctrl+v', (error) => {
        if (error) {
          console.error('粘贴失败:', error);
        }
      });
    }
  }, 100);
}

function registerShortcut() {
  const shortcut = process.platform === 'darwin' ? 'Command+Shift+I' : 'Ctrl+Shift+I';
  
  const success = globalShortcut.register(shortcut, () => {
    console.log(`快捷键触发: ${shortcut}`);
    
    if (isConnected && ws && ws.readyState === WebSocket.OPEN) {
      try {
        ws.send(JSON.stringify({ type: 'wake' }));
        if (mainWindow && mainWindow.webContents) {
          mainWindow.webContents.send('shortcut-triggered');
        }
      } catch (e) {
        console.error('发送唤醒消息失败:', e);
        reconnect();
        if (mainWindow && mainWindow.webContents) {
          mainWindow.webContents.send('no-connection');
        }
      }
    } else {
      console.log('未连接，尝试重连');
      reconnect();
      if (mainWindow && mainWindow.webContents) {
        mainWindow.webContents.send('no-connection');
      }
      mainWindow.show();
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

// IPC 处理
ipcMain.on('quit-app', () => {
  quitApp();
});

ipcMain.on('reconnect', () => {
  reconnect();
});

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
