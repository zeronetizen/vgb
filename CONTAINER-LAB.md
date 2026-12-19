# container-lab

自研容器地基验证仓（自测，不发行）。

- 底座：NewBlackbox（Apache-2.0，见 LICENSE），vendored 于提交 89b59836c66f173756a4ae258cf379a957649820（2026-12-19 克隆）。
- 目标规格：安卓 11 起、只 arm64、真 GMS、「真」系统（标准语义完整、全层答复自洽）、凭证库全接管（本体统一持有、客体进程内薄接线）。
- 上游自带 CI 工作流未带入（内含上游自己的通知配置），本仓 CI 见 .github/workflows/build.yml：JDK 21 + SDK 35 + NDK 29.0.13846066，构建 :app:assembleDebug 并上传 APK 产物。
- 选型与验证报告在助手工作区 container-selection/（00-summary、01–08 分册）。

- Debug signing is fixed (public debug keystore) so CI builds overlay-install and space data survives.
