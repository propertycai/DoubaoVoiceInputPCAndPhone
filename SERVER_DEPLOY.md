# 服务器部署指南

## 📦 需要上传的文件

只需要上传 `remote-input-server` 文件夹中的这些文件：
```
remote-input-server/
├── server.js          # 服务器主程序
├── package.json       # 依赖配置
└── README.md          # 说明文档（可选）
```

## 🚀 部署步骤

### 1. 停止旧的服务器进程

```bash
# 查找正在运行的 node 进程
ps aux | grep node

# 或者查找特定端口的进程
lsof -i :8765

# 找到进程ID后，杀掉进程
kill -9 <进程ID>

# 或者一键杀掉所有 node server.js 进程
pkill -f "node.*server.js"
```

### 2. 上传新文件

使用 scp 或 SFTP 上传文件到服务器：

```bash
# 方法1: 使用 scp 上传整个文件夹
scp -r remote-input-server root@8.140.215.141:/root/

# 方法2: 只上传 server.js（如果已有 package.json）
scp remote-input-server/server.js root@8.140.215.141:/root/remote-input-server/
```

### 3. 在服务器上安装依赖（首次部署需要）

```bash
# SSH 登录服务器
ssh root@8.140.215.141

# 进入项目目录
cd /root/remote-input-server

# 安装依赖（如果是首次部署或 package.json 有变化）
npm install
```

### 4. 启动新的服务器

```bash
# 方法1: 前台运行（测试用）
node server.js

# 方法2: 后台运行（推荐）
nohup node server.js > server.log 2>&1 &

# 方法3: 使用 pm2（最推荐，可以自动重启）
npm install -g pm2
pm2 start server.js --name remote-input-server
pm2 save
pm2 startup
```

### 5. 验证服务器运行

```bash
# 查看进程
ps aux | grep node

# 查看端口
lsof -i :8765

# 查看日志（如果用 nohup）
tail -f server.log

# 查看日志（如果用 pm2）
pm2 logs remote-input-server
```

## 🔧 常用命令

### 使用 pm2 管理（推荐）

```bash
# 启动
pm2 start server.js --name remote-input-server

# 停止
pm2 stop remote-input-server

# 重启
pm2 restart remote-input-server

# 查看状态
pm2 status

# 查看日志
pm2 logs remote-input-server

# 删除进程
pm2 delete remote-input-server

# 保存配置（开机自启）
pm2 save
pm2 startup
```

### 不使用 pm2

```bash
# 启动
nohup node server.js > server.log 2>&1 &

# 停止
pkill -f "node.*server.js"

# 查看日志
tail -f server.log
```

## 🔍 故障排查

### 端口被占用

```bash
# 查看端口占用
lsof -i :8765

# 杀掉占用端口的进程
kill -9 <进程ID>
```

### 防火墙设置

```bash
# 检查防火墙状态
systemctl status firewalld

# 开放 8765 端口
firewall-cmd --zone=public --add-port=8765/tcp --permanent
firewall-cmd --reload

# 或者在阿里云控制台的安全组规则中添加 8765 端口
```

### 查看服务器日志

```bash
# 实时查看日志
tail -f server.log

# 查看最后 100 行
tail -n 100 server.log

# 搜索错误
grep -i error server.log
```

## 📝 快速更新脚本

创建一个更新脚本 `update.sh`：

```bash
#!/bin/bash

echo "停止旧服务..."
pm2 stop remote-input-server

echo "备份旧文件..."
cp server.js server.js.backup

echo "上传新文件后按回车继续..."
read

echo "启动新服务..."
pm2 start server.js --name remote-input-server

echo "查看状态..."
pm2 status

echo "查看日志..."
pm2 logs remote-input-server --lines 20
```

使用方法：
```bash
chmod +x update.sh
./update.sh
```

## ✅ 部署检查清单

- [ ] 停止旧进程
- [ ] 上传新的 server.js
- [ ] 检查 package.json 是否需要更新
- [ ] 运行 npm install（如果需要）
- [ ] 启动新服务
- [ ] 检查端口 8765 是否监听
- [ ] 测试 PC 端连接
- [ ] 测试 Android 端连接
- [ ] 查看服务器日志确认无错误
