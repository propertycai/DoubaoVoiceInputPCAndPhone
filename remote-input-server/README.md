# 远程输入服务端

## 部署步骤

1. 安装依赖：
```bash
npm install
```

2. 启动服务（测试）：
```bash
npm start
```

3. 后台运行（生产）：
```bash
# 安装 pm2
npm install -g pm2

# 启动服务
pm2 start server.js --name remote-input

# 查看日志
pm2 logs remote-input

# 查看状态
pm2 status

# 重启服务
pm2 restart remote-input

# 停止服务
pm2 stop remote-input

# 设置开机自启
pm2 startup
pm2 save
```

## 防火墙设置

确保开放 8765 端口：
```bash
# 阿里云安全组规则
# 入方向：TCP 8765 允许 0.0.0.0/0

# 或者使用 firewalld
firewall-cmd --zone=public --add-port=8765/tcp --permanent
firewall-cmd --reload
```

## 日志说明

- `[服务器] PC 已注册` - PC 客户端连接成功
- `[服务器] Android 已注册` - Android 客户端连接成功
- `[服务器] 通知 XX: YY 在线/离线` - 状态同步消息
- `[服务器] 转发文字 -> PC` - 消息转发成功
- `[服务器] XX 心跳超时，断开` - 客户端无响应被断开

## 故障排查

1. **客户端连不上**
   - 检查防火墙是否开放 8765 端口
   - 检查服务是否正常运行：`pm2 status`
   - 查看服务日志：`pm2 logs remote-input`

2. **连接不稳定**
   - 查看日志中是否有频繁的"心跳超时"
   - 检查网络是否稳定
   - 确认客户端版本是最新的

3. **状态不同步**
   - 重启服务：`pm2 restart remote-input`
   - 客户端重新连接
