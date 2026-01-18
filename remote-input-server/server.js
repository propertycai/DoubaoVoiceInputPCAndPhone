const WebSocket = require('ws');

const PORT = 8765;

// 存储连接的客户端
const clients = {
  pc: null,      // PC 客户端
  android: null  // Android 客户端
};

const wss = new WebSocket.Server({ port: PORT, host: '0.0.0.0' });

console.log(`WebSocket 服务器启动: ws://0.0.0.0:${PORT}`);
console.log(`外网地址: ws://8.140.215.141:${PORT}`);

wss.on('connection', (ws, req) => {
  const ip = req.socket.remoteAddress;
  console.log(`新连接来自: ${ip}`);
  
  ws.on('message', (message) => {
    try {
      const data = JSON.parse(message.toString());
      console.log('收到消息:', data);
      
      switch (data.type) {
        case 'register':
          // 客户端注册身份
          if (data.client === 'pc') {
            clients.pc = ws;
            ws.clientType = 'pc';
            console.log('PC 客户端已注册');
            ws.send(JSON.stringify({ type: 'registered', client: 'pc' }));
            
            // 通知 Android 端 PC 已连接
            if (clients.android && clients.android.readyState === WebSocket.OPEN) {
              clients.android.send(JSON.stringify({ type: 'pc_status', online: true }));
            }
          } else if (data.client === 'android') {
            clients.android = ws;
            ws.clientType = 'android';
            console.log('Android 客户端已注册');
            ws.send(JSON.stringify({ 
              type: 'registered', 
              client: 'android',
              pc_online: clients.pc && clients.pc.readyState === WebSocket.OPEN
            }));
            
            // 通知 PC 端 Android 已连接
            if (clients.pc && clients.pc.readyState === WebSocket.OPEN) {
              clients.pc.send(JSON.stringify({ type: 'android_status', online: true }));
            }
          }
          break;
          
        case 'wake':
          // PC 请求唤醒 Android
          if (clients.android && clients.android.readyState === WebSocket.OPEN) {
            clients.android.send(JSON.stringify({ type: 'wake' }));
            console.log('已发送唤醒信号到 Android');
          } else {
            ws.send(JSON.stringify({ type: 'error', message: 'Android 未连接' }));
          }
          break;
          
        case 'text':
          // Android 发送文字到 PC
          if (clients.pc && clients.pc.readyState === WebSocket.OPEN) {
            clients.pc.send(JSON.stringify({ type: 'text', content: data.content }));
            console.log('已转发文字到 PC:', data.content.substring(0, 50));
          } else {
            ws.send(JSON.stringify({ type: 'error', message: 'PC 未连接' }));
          }
          break;
          
        case 'ping':
          ws.send(JSON.stringify({ type: 'pong' }));
          break;
      }
    } catch (e) {
      console.error('解析消息失败:', e);
    }
  });
  
  ws.on('close', () => {
    console.log(`连接断开: ${ws.clientType || 'unknown'}`);
    
    if (ws.clientType === 'pc') {
      clients.pc = null;
      // 通知 Android
      if (clients.android && clients.android.readyState === WebSocket.OPEN) {
        clients.android.send(JSON.stringify({ type: 'pc_status', online: false }));
      }
    } else if (ws.clientType === 'android') {
      clients.android = null;
      // 通知 PC
      if (clients.pc && clients.pc.readyState === WebSocket.OPEN) {
        clients.pc.send(JSON.stringify({ type: 'android_status', online: false }));
      }
    }
  });
  
  ws.on('error', (err) => {
    console.error('WebSocket 错误:', err);
  });
});

// 定期清理断开的连接
setInterval(() => {
  if (clients.pc && clients.pc.readyState !== WebSocket.OPEN) {
    clients.pc = null;
  }
  if (clients.android && clients.android.readyState !== WebSocket.OPEN) {
    clients.android = null;
  }
}, 30000);

console.log('服务器就绪，等待连接...');
