# 远程输入 - Remote Input

用手机输入法（如豆包语音输入）为电脑输入文字。

## 工作原理

1. 电脑端运行 Electron 应用，启动 WebSocket 服务器
2. 手机端 APP 连接到电脑的 WebSocket 服务器
3. 在电脑上按快捷键 `Cmd+Shift+I` (Mac) 或 `Ctrl+Shift+I` (Windows)
4. 手机 APP 自动弹出输入界面
5. 在手机上输入文字（可以用豆包语音输入）
6. 点击发送，文字自动输入到电脑当前光标位置

## 桌面端安装

```bash
cd remote-input
npm install
npm start
```

### 打包

```bash
# Mac
npm run build:mac

# Windows
npm run build:win
```

### macOS 权限设置

首次运行需要在 系统偏好设置 > 安全性与隐私 > 辅助功能 中允许此应用控制电脑。

## Android 端安装

1. 用 Android Studio 打开 `remote-input-android` 目录
2. 构建并安装到手机

## 使用方法

1. 确保手机和电脑在同一 WiFi 网络
2. 启动电脑端应用，记下显示的 IP 地址和端口
3. 在手机 APP 中输入服务器地址（如 `192.168.1.100:8765`）
4. 点击连接
5. 在电脑上需要输入时，按快捷键
6. 手机会自动弹出，输入后点发送

## 部署到云服务器

如需通过公网使用：

1. 在云服务器上运行 WebSocket 服务
2. 修改手机 APP 连接地址为云服务器地址
3. 确保服务器防火墙开放 8765 端口
