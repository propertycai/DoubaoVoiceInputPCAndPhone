const { app, BrowserWindow, globalShortcut, Tray, Menu, clipboard, ipcMain, nativeImage } = require('electron');
const WebSocket = require('ws');
const path = require('path');
const os = require('os');
const fs = require('fs');
const { exec } = require('child_process');

let mainWindow;
let tray;
let wss;
let connectedClient = null;
let currentShortcut = null;

// 配置文件路径
const configPath = path.join(app.getPath('userData'), 'config.json');

// 默认配置
const defaultConfig = {
  shortcut: process.platform === 'darwin' ? 'Command+Shift+I' : 'Ctrl+Shift+I'
};

// 读取配置
function loadConfig() {
  try {
    if (fs.existsSync(configPath)) {
      return JSON.parse(fs.readFileSync(configPath, 'utf8'));
    }
  } catch (e) {
    console.error('读取配置失败:', e);
  }
  return defaultConfig;
}

// 保存配置
function saveConfig(config) {
  try {
    fs.writeFileSync(configPath, JSON.stringify(config, null, 2));
    return true;
  } catch (e) {
    console.error('保存配置失败:', e);
    return false;
  }
}

// 获取本机局域网 IP
function getLocalIP() {
  const interfaces = os.networkInterfaces();
  for (const name of Object.keys(interfaces)) {
    for (const iface of interfaces[name]) {
      if (iface.family === 'IPv4' && !iface.internal) {
        return iface.address;
      }
    }
  }
  return '127.0.0.1';
}

const PORT = 8765;
const localIP = getLocalIP();

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 450,
    height: 480,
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
    { type: 'separator' },
    { label: '退出', click: () => {
      app.isQuitting = true;
      app.quit();
    }}
  ]);
  
  tray.setToolTip('远程输入');
  tray.setContextMenu(contextMenu);
  tray.on('click', () => mainWindow.show());
}

function startWebSocketServer() {
  wss = new WebSocket.Server({ port: PORT, host: '0.0.0.0' });
  
  console.log(`WebSocket 服务器启动: ws://${localIP}:${PORT}`);
  
  wss.on('connection', (ws) => {
    console.log('Android 客户端已连接');
    connectedClient = ws;
    
    if (mainWindow && mainWindow.webContents) {
      mainWindow.webContents.send('connection-status', true);
    }
    
    ws.on('message', (message) => {
      try {
        const data = JSON.parse(message.toString());
        
        if (data.type === 'text') {
          simulateTyping(data.content);
        }
      } catch (e) {
        console.error('解析消息失败:', e);
      }
    });
    
    ws.on('close', () => {
      console.log('Android 客户端断开');
      connectedClient = null;
      if (mainWindow && mainWindow.webContents) {
        mainWindow.webContents.send('connection-status', false);
      }
    });
    
    ws.on('error', (err) => {
      console.error('WebSocket 错误:', err);
    });
  });
  
  wss.on('error', (err) => {
    console.error('服务器错误:', err);
  });
}

function simulateTyping(text) {
  console.log('收到文字，准备输入:', text);
  
  // 先写入剪贴板
  clipboard.writeText(text);
  console.log('已写入剪贴板');
  
  // 通知界面已收到文字
  if (mainWindow && mainWindow.webContents) {
    mainWindow.webContents.send('received-text', text);
  }
  
  // 延迟执行粘贴
  setTimeout(() => {
    if (process.platform === 'darwin') {
      const cmd = `osascript -e 'tell application "System Events" to keystroke "v" using command down'`;
      exec(cmd, (error, stdout, stderr) => {
        if (error) {
          console.error('模拟粘贴失败:', error.message);
          console.error('请确保已在 系统设置 > 隐私与安全性 > 辅助功能 中授权此应用');
          if (mainWindow && mainWindow.webContents) {
            mainWindow.webContents.send('paste-error', '粘贴失败，请检查辅助功能权限。文字已复制到剪贴板，可手动 Cmd+V 粘贴。');
          }
        } else {
          console.log('粘贴成功');
        }
      });
    } else {
      const cmd = `powershell -command "$wshell = New-Object -ComObject wscript.shell; $wshell.SendKeys('^v')"`;
      exec(cmd, (error, stdout, stderr) => {
        if (error) {
          console.error('模拟粘贴失败:', error.message);
          if (mainWindow && mainWindow.webContents) {
            mainWindow.webContents.send('paste-error', '粘贴失败。文字已复制到剪贴板，可手动 Ctrl+V 粘贴。');
          }
        } else {
          console.log('粘贴成功');
        }
      });
    }
  }, 150);
}

function triggerWakeUp() {
  console.log('快捷键触发，唤醒手机输入');
  
  if (connectedClient && connectedClient.readyState === WebSocket.OPEN) {
    connectedClient.send(JSON.stringify({ type: 'wake' }));
    if (mainWindow && mainWindow.webContents) {
      mainWindow.webContents.send('shortcut-triggered');
    }
  } else {
    if (mainWindow && mainWindow.webContents) {
      mainWindow.webContents.send('no-connection');
    }
    mainWindow.show();
  }
}

// 注册快捷键
function registerShortcut(shortcut) {
  // 先注销旧的快捷键
  if (currentShortcut) {
    globalShortcut.unregister(currentShortcut);
  }
  
  // 检查快捷键是否已被占用
  if (globalShortcut.isRegistered(shortcut)) {
    return { success: false, error: '该快捷键已被其他应用占用' };
  }
  
  // 尝试注册新快捷键
  const success = globalShortcut.register(shortcut, triggerWakeUp);
  
  if (success) {
    currentShortcut = shortcut;
    return { success: true };
  } else {
    // 注册失败，恢复旧快捷键
    if (currentShortcut) {
      globalShortcut.register(currentShortcut, triggerWakeUp);
    }
    return { success: false, error: '快捷键注册失败，可能格式不正确或已被占用' };
  }
}

// 验证快捷键格式
function validateShortcut(shortcut) {
  const validModifiers = ['Command', 'Cmd', 'Control', 'Ctrl', 'Alt', 'Option', 'Shift', 'Super', 'Meta'];
  const validKeys = [
    // 字母
    ...'ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split(''),
    // 数字
    ...'0123456789'.split(''),
    // 功能键
    'F1', 'F2', 'F3', 'F4', 'F5', 'F6', 'F7', 'F8', 'F9', 'F10', 'F11', 'F12',
    // 特殊键
    'Space', 'Tab', 'Enter', 'Return', 'Escape', 'Backspace', 'Delete',
    'Up', 'Down', 'Left', 'Right', 'Home', 'End', 'PageUp', 'PageDown',
    // 符号键
    '-', '=', '[', ']', '\\', ';', "'", ',', '.', '/', '`',
    'Plus', 'Minus', 'Equal',
    // 小键盘
    'num0', 'num1', 'num2', 'num3', 'num4', 'num5', 'num6', 'num7', 'num8', 'num9',
    'numadd', 'numsub', 'nummult', 'numdiv', 'numdec'
  ];
  
  const parts = shortcut.split('+').map(p => p.trim());
  
  if (parts.length < 2) {
    return { valid: false, error: '快捷键必须包含至少一个修饰键和一个普通键' };
  }
  
  const key = parts[parts.length - 1];
  const modifiers = parts.slice(0, -1);
  
  // 检查修饰键
  for (const mod of modifiers) {
    if (!validModifiers.some(v => v.toLowerCase() === mod.toLowerCase())) {
      return { valid: false, error: `无效的修饰键: ${mod}` };
    }
  }
  
  // 检查主键
  if (!validKeys.some(v => v.toLowerCase() === key.toLowerCase())) {
    return { valid: false, error: `无效的按键: ${key}` };
  }
  
  return { valid: true };
}

// IPC 处理
ipcMain.handle('get-server-info', () => {
  return { ip: localIP, port: PORT };
});

ipcMain.handle('get-config', () => {
  return loadConfig();
});

ipcMain.handle('set-shortcut', (event, shortcut) => {
  // 验证格式
  const validation = validateShortcut(shortcut);
  if (!validation.valid) {
    return { success: false, error: validation.error };
  }
  
  // 尝试注册
  const result = registerShortcut(shortcut);
  
  if (result.success) {
    // 保存配置
    const config = loadConfig();
    config.shortcut = shortcut;
    saveConfig(config);
  }
  
  return result;
});

ipcMain.handle('get-current-shortcut', () => {
  return currentShortcut;
});

app.whenReady().then(() => {
  createWindow();
  createTray();
  startWebSocketServer();
  
  // 加载并注册保存的快捷键
  const config = loadConfig();
  const result = registerShortcut(config.shortcut);
  if (!result.success) {
    console.error('注册快捷键失败:', result.error);
    // 尝试使用默认快捷键
    registerShortcut(defaultConfig.shortcut);
  }
  
  mainWindow.webContents.on('did-finish-load', () => {
    mainWindow.webContents.send('server-info', { ip: localIP, port: PORT });
    mainWindow.webContents.send('shortcut-loaded', currentShortcut);
  });
});

app.on('will-quit', () => {
  globalShortcut.unregisterAll();
  if (wss) wss.close();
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
