const WebSocket = require('ws');

const PORT = 8765;

// 存储所有连接的客户端
const pcClients = new Map(); // key: clientId, value: { ws, name, ip, lastSeen }
const androidClients = new Map(); // key: clientId, value: { ws, ip, lastSeen }

const wss = new WebSocket.Server({ port: PORT, host: '0.0.0.0' });

console.log(`WebSocket 服务器启动: ws://0.0.0.0:${PORT}`);
console.log(`外网地址: ws://8.140.215.141:${PORT}`);

function generateClientId() {
  return Date.now().toString(36) + Math.random().toString(36).substr(2);
}

function getPcList() {
  const list = [];
  pcClients.forEach((client, id) => {
    if (client.ws.readyState === WebSocket.OPEN) {
      list.push({
        id: id,
        name: client.name,
        ip: client.ip,
        online: true
      });
    }
  });
  return list;
}

function getAndroidList() {
  const list = [];
  androidClients.forEach((client, id) => {
    if (client.ws.readyState === WebSocket.OPEN) {
      list.push({
        id: id,
        ip: client.ip,
        online: true
      });
    }
  });
  return list;
}

function broadcastPcList() {
  const pcList = getPcList();
  const message = JSON.stringify({ type: 'pc_list', pcs: pcList });
  
  androidClients.forEach((client) => {
    if (client.ws.readyState === WebSocket.OPEN) {
      client.ws.send(message);
    }
  });
}

function broadcastAndroidList() {
  const androidList = getAndroidList();
  const message = JSON.stringify({ type: 'android_list', androids: androidList });
  
  pcClients.forEach((client) => {
    if (client.ws.readyState === WebSocket.OPEN) {
      client.ws.send(message);
    }
  });
}

wss.on('connection', (ws, req) => {
  const ip = req.socket.remoteAddress;
  console.log(`新连接来自: ${ip}`);
  
  let clientId = null;
  let clientType = null;
  
  ws.on('message', (message) => {
    try {
      const data = JSON.parse(message.toString());
      
      switch (data.type) {
        case 'register':
          if (data.client === 'pc') {
            clientId = data.clientId || generateClientId();
            clientType = 'pc';
            
            const pcName = data.name || `电脑-${clientId.substr(0, 6)}`;
            
            pcClients.set(clientId, {
              ws: ws,
              name: pcName,
              ip: ip,
              lastSeen: Date.now()
            });
            
            ws.clientId = clientId;
            ws.clientType = 'pc';
            
            console.log(`PC 客户端已注册: ${pcName} (${clientId})`);
            
            ws.send(JSON.stringify({ 
              type: 'registered', 
              client: 'pc',
              clientId: clientId,
              name: pcName,
              androids: getAndroidList()
            }));
            
            // 通知所有 Android 更新 PC 列表
            broadcastPcList();
            
          } else if (data.client === 'android') {
            clientId = data.clientId || generateClientId();
            clientType = 'android';
            
            androidClients.set(clientId, {
              ws: ws,
              ip: ip,
              lastSeen: Date.now()
            });
            
            ws.clientId = clientId;
            ws.clientType = 'android';
            
            console.log(`Android 客户端已注册: ${clientId}`);
            
            ws.send(JSON.stringify({ 
              type: 'registered', 
              client: 'android',
              clientId: clientId,
              pcs: getPcList()
            }));
            
            // 通知所有 PC 更新 Android 列表
            broadcastAndroidList();
          }
          break;
          
        case 'wake':
          // PC 请求唤醒 Android
          if (androidClients.size > 0) {
            androidClients.forEach((client) => {
              if (client.ws.readyState === WebSocket.OPEN) {
                client.ws.send(JSON.stringify({ 
                  type: 'wake',
                  from: clientId 
                }));
              }
            });
            console.log('已发送唤醒信号到所有 Android');
          } else {
            ws.send(JSON.stringify({ type: 'error', message: 'Android 未连接' }));
          }
          break;
          
        case 'text':
          // Android 发送文字到指定的 PC
          const targetPcs = data.targets || []; // 目标 PC 的 clientId 数组
          
          if (targetPcs.length === 0) {
            ws.send(JSON.stringify({ type: 'error', message: '未选择目标电脑' }));
            break;
          }
          
          let successCount = 0;
          targetPcs.forEach((targetId) => {
            const targetPc = pcClients.get(targetId);
            if (targetPc && targetPc.ws.readyState === WebSocket.OPEN) {
              targetPc.ws.send(JSON.stringify({ 
                type: 'text', 
                content: data.content 
              }));
              successCount++;
            }
          });
          
          console.log(`已转发文字到 ${successCount}/${targetPcs.length} 台电脑`);
          
          ws.send(JSON.stringify({ 
            type: 'text_sent', 
            success: successCount,
            total: targetPcs.length 
          }));
          break;
          
        case 'ping':
          ws.send(JSON.stringify({ type: 'pong' }));
          
          // 更新最后活跃时间
          if (clientType === 'pc' && clientId) {
            const client = pcClients.get(clientId);
            if (client) {
              client.lastSeen = Date.now();
            }
          } else if (clientType === 'android' && clientId) {
            const client = androidClients.get(clientId);
            if (client) {
              client.lastSeen = Date.now();
            }
          }
          break;
      }
    } catch (e) {
      console.error('解析消息失败:', e);
    }
  });
  
  ws.on('close', () => {
    console.log(`连接断开: ${clientType || 'unknown'} (${clientId || 'unknown'})`);
    
    if (clientType === 'pc' && clientId) {
      pcClients.delete(clientId);
      // 通知所有 Android 更新 PC 列表
      broadcastPcList();
    } else if (clientType === 'android' && clientId) {
      androidClients.delete(clientId);
      // 通知所有 PC 更新 Android 列表
      broadcastAndroidList();
    }
  });
  
  ws.on('error', (err) => {
    console.error('WebSocket 错误:', err);
  });
});

// 定期清理断开的连接
setInterval(() => {
  const now = Date.now();
  const timeout = 90000; // 90秒超时，给足够的时间
  
  let pcChanged = false;
  let androidChanged = false;
  
  pcClients.forEach((client, id) => {
    if (client.ws.readyState !== WebSocket.OPEN || now - client.lastSeen > timeout) {
      console.log(`清理断开的 PC: ${id}`);
      pcClients.delete(id);
      pcChanged = true;
    }
  });
  
  androidClients.forEach((client, id) => {
    if (client.ws.readyState !== WebSocket.OPEN || now - client.lastSeen > timeout) {
      console.log(`清理断开的 Android: ${id}`);
      androidClients.delete(id);
      androidChanged = true;
    }
  });
  
  // 通知更新列表
  if (pcChanged) {
    broadcastPcList();
  }
  if (androidChanged) {
    broadcastAndroidList();
  }
}, 30000);

console.log('服务器就绪，等待连接...');
