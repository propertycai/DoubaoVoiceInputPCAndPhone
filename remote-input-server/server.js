const WebSocket = require('ws');

const PORT = 8765;

const clients = {
  pc: null,
  android: null
};

const wss = new WebSocket.Server({ 
  port: PORT, 
  host: '0.0.0.0',
  clientTracking: true,
  perMessageDeflate: false
});

console.log(`[服务器] 启动成功`);
console.log(`[服务器] 监听端口: ${PORT}`);
console.log(`[服务器] 外网地址: ws://8.140.215.141:${PORT}`);

function cleanupConnection(ws) {
  if (ws.heartbeatInterval) {
    clearInterval(ws.heartbeatInterval);
    ws.heartbeatInterval = null;
  }
}

function startHeartbeat(ws) {
  cleanupConnection(ws);
  
  ws.isAlive = true;
  
  ws.heartbeatInterval = setInterval(() => {
    if (ws.readyState === WebSocket.OPEN) {
      if (ws.isAlive === false) {
        console.log(`[服务器] ${ws.clientType} 心跳超时，断开`);
        cleanupConnection(ws);
        return ws.terminate();
      }
      ws.isAlive = false;
      ws.ping();
    } else {
      cleanupConnection(ws);
    }
  }, 20000);
}

function safeSend(ws, data) {
  if (ws && ws.readyState === WebSocket.OPEN) {
    try {
      ws.send(JSON.stringify(data));
      return true;
    } catch (e) {
      console.error(`[服务器] 发送失败:`, e.message);
      return false;
    }
  }
  return false;
}

wss.on('connection', (ws, req) => {
  const ip = req.socket.remoteAddress;
  console.log(`[服务器] 新连接: ${ip}`);
  
  ws.isAlive = true;
  
  ws.on('pong', () => {
    ws.isAlive = true;
  });
  
  ws.on('message', (message) => {
    try {
      const data = JSON.parse(message.toString());
      
      switch (data.type) {
        case 'register':
          if (data.client === 'pc') {
            // 清理旧 PC 连接
            if (clients.pc && clients.pc !== ws) {
              console.log(`[服务器] 清理旧 PC 连接`);
              cleanupConnection(clients.pc);
              try {
                clients.pc.terminate();
              } catch (e) {}
            }
            
            clients.pc = ws;
            ws.clientType = 'pc';
            console.log(`[服务器] PC 已注册`);
            
            startHeartbeat(ws);
            
            const androidOnline = clients.android && clients.android.readyState === WebSocket.OPEN;
            console.log(`[服务器] 通知 PC: Android ${androidOnline ? '在线' : '离线'}`);
            
            const sent = safeSend(ws, { 
              type: 'registered', 
              client: 'pc',
              android_online: androidOnline
            });
            
            if (!sent) {
              console.error(`[服务器] PC 注册响应发送失败`);
              clients.pc = null;  // 清除引用
              cleanupConnection(ws);
              ws.terminate();
              return;
            }
            
            // 通知 Android
            if (clients.android && clients.android.readyState === WebSocket.OPEN) {
              console.log(`[服务器] 通知 Android: PC 在线`);
              const sent = safeSend(clients.android, { type: 'pc_status', online: true });
              if (!sent) {
                console.error(`[服务器] 通知 Android 失败，清理 Android 连接`);
                cleanupConnection(clients.android);
                try {
                  clients.android.terminate();
                } catch (e) {}
                clients.android = null;
              }
            }
            
          } else if (data.client === 'android') {
            // 清理旧 Android 连接
            if (clients.android && clients.android !== ws) {
              console.log(`[服务器] 清理旧 Android 连接`);
              cleanupConnection(clients.android);
              try {
                clients.android.terminate();
              } catch (e) {}
            }
            
            clients.android = ws;
            ws.clientType = 'android';
            console.log(`[服务器] Android 已注册`);
            
            startHeartbeat(ws);
            
            const pcOnline = clients.pc && clients.pc.readyState === WebSocket.OPEN;
            console.log(`[服务器] 通知 Android: PC ${pcOnline ? '在线' : '离线'}`);
            
            const sent = safeSend(ws, { 
              type: 'registered', 
              client: 'android',
              pc_online: pcOnline
            });
            
            if (!sent) {
              console.error(`[服务器] Android 注册响应发送失败`);
              clients.android = null;  // 清除引用
              cleanupConnection(ws);
              ws.terminate();
              return;
            }
            
            // 通知 PC
            if (clients.pc && clients.pc.readyState === WebSocket.OPEN) {
              console.log(`[服务器] 通知 PC: Android 在线`);
              const sent = safeSend(clients.pc, { type: 'android_status', online: true });
              if (!sent) {
                console.error(`[服务器] 通知 PC 失败，清理 PC 连接`);
                cleanupConnection(clients.pc);
                try {
                  clients.pc.terminate();
                } catch (e) {}
                clients.pc = null;
              }
            }
          }
          break;
          
        case 'wake':
          if (clients.android && clients.android.readyState === WebSocket.OPEN) {
            const sent = safeSend(clients.android, { type: 'wake' });
            if (sent) {
              console.log(`[服务器] 转发唤醒信号 -> Android`);
            } else {
              console.error(`[服务器] 唤醒信号发送失败`);
            }
          } else {
            console.log(`[服务器] Android 离线，无法唤醒`);
            const sent = safeSend(ws, { type: 'error', message: 'Android 未连接' });
            if (!sent) {
              console.error(`[服务器] 发送错误消息失败，连接可能已断开`);
            }
          }
          break;
          
        case 'text':
          if (clients.pc && clients.pc.readyState === WebSocket.OPEN) {
            const sent = safeSend(clients.pc, { type: 'text', content: data.content });
            if (sent) {
              console.log(`[服务器] 转发文字 -> PC: ${data.content.substring(0, 30)}...`);
            } else {
              console.error(`[服务器] 文字转发失败`);
              const sent = safeSend(ws, { type: 'error', message: 'PC 发送失败' });
              if (!sent) {
                console.error(`[服务器] 发送错误消息失败，连接可能已断开`);
              }
            }
          } else {
            console.log(`[服务器] PC 离线，无法发送`);
            const sent = safeSend(ws, { type: 'error', message: 'PC 未连接' });
            if (!sent) {
              console.error(`[服务器] 发送错误消息失败，连接可能已断开`);
            }
          }
          break;
      }
    } catch (e) {
      console.error(`[服务器] 解析消息失败:`, e.message);
    }
  });
  
  ws.on('close', () => {
    console.log(`[服务器] 连接断开: ${ws.clientType || 'unknown'}`);
    
    cleanupConnection(ws);
    
    // 只有已注册的客户端才需要通知对方
    if (ws.clientType === 'pc' && clients.pc === ws) {
      clients.pc = null;
      if (clients.android && clients.android.readyState === WebSocket.OPEN) {
        console.log(`[服务器] 通知 Android: PC 离线`);
        const sent = safeSend(clients.android, { type: 'pc_status', online: false });
        if (!sent) {
          console.error(`[服务器] 通知 Android 失败，清理 Android 连接`);
          cleanupConnection(clients.android);
          try {
            clients.android.terminate();
          } catch (e) {}
          clients.android = null;
        }
      }
    } else if (ws.clientType === 'android' && clients.android === ws) {
      clients.android = null;
      if (clients.pc && clients.pc.readyState === WebSocket.OPEN) {
        console.log(`[服务器] 通知 PC: Android 离线`);
        const sent = safeSend(clients.pc, { type: 'android_status', online: false });
        if (!sent) {
          console.error(`[服务器] 通知 PC 失败，清理 PC 连接`);
          cleanupConnection(clients.pc);
          try {
            clients.pc.terminate();
          } catch (e) {}
          clients.pc = null;
        }
      }
    }
  });
  
  ws.on('error', (err) => {
    console.error(`[服务器] WebSocket 错误 (${ws.clientType}):`, err.message);
    cleanupConnection(ws);
  });
});

wss.on('error', (err) => {
  console.error(`[服务器] 服务器错误:`, err);
});

// 进程退出时清理
process.on('SIGINT', () => {
  console.log(`[服务器] 收到退出信号，清理连接...`);
  wss.clients.forEach((ws) => {
    cleanupConnection(ws);
    ws.close();
  });
  process.exit(0);
});

console.log(`[服务器] 等待客户端连接...`);
