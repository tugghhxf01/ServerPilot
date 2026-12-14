# ServerPilot

Android 原生 SSH / SFTP / FTP 服务器管理客户端开发原型。

## 当前实现
- Kotlin + Jetpack Compose 原生 UI，深色/浅色主题
- SSH 密码 / 私钥认证
- SSH exec 命令执行（不是完整 PTY）
- SFTP 目录列举、文件读取接口和删除
- Linux 负载/内存/磁盘/运行时间概览
- FTP/FTPS 仅加入依赖和占位页面，尚无连接/传输功能

## 重要安全警告
**此仓库当前版本仅用于隔离测试，不要输入真实生产服务器密码或私钥。**
SSH 主机密钥验证使用宽松验证器，无法确认服务器身份，存在中间人攻击风险。凭据也未使用 Android Keystore 加密保存。请勿将其当作可安全运维的正式客户端。

## 尚未实现
- 完整交互式 SSH PTY（vim、tmux、top 全屏交互、方向键、Ctrl+C、Tab、窗口尺寸同步）
- SFTP 上传、下载、重命名、新建目录及编辑
- FTP/FTPS 站点连接和文件传输
- 多服务器安全持久化、Host Key 指纹确认/固定
- 生产级错误处理与安全测试

## 云端构建
仓库的 GitHub Actions workflow 名为 **Build ServerPilot APK**。
1. 打开仓库 Actions 页面。
2. 选择 Build ServerPilot APK，点击 Run workflow。
3. 构建成功后下载 Artifacts 中的 `ServerPilot-debug-apk`。
4. 解压后得到 `app-debug.apk`。

推送到 main/master 分支中的应用或 Gradle 文件也会自动触发构建。

## 技术环境
- JDK 17
- Android SDK Platform 35
- Gradle 8.9
- Android Gradle Plugin 8.7.3
