# 黄果短剧 (huangguoapp)

基于 React 19 + Vite + Tailwind CSS + Capacitor 8 构建的跨端短剧 / 漫剧客户端，Android 端原生集成 AndroidX Media3 双核预加载播放插件。

## 目录结构

```text
src/
  App.tsx                  应用壳与四栏导航（首页 / 追剧 / 搜索 / 我的）
  components/              DiscoverView、FollowingView、SearchView、ProfileView 等视图
  components/player/       TheaterPlayer 拆分子模块（原生 Media3、懒加载 HLS、手势、浮层）
  hooks/useUserLibrary.ts  收藏、追剧快照、观看历史与接口配置持久化
  plugins/media3Player.ts  Capacitor 原生 Media3 插件接口定义
  services/                apiAdapter、dramaApi、edgeApiCrypto、imageDecryptor、preloadManager 等
  types/drama.ts           全站剧集与状态类型定义
android/                   Capacitor Android 工程及 Media3PlayerPlugin 原生实现
scripts/                   回归测试脚本（player-regression.test.mjs）
```

## 常用命令

```bash
# 本地开发预览（端口 3000）
bun run dev

# TypeScript 类型检查与回归测试
bun run lint
bun run test

# 构建前端产物并同步至 Android 工程
bun run build
bun run cap:sync

# 打包 Android APK（产物输出到 android/app/build/outputs/apk/）
bun run cap:build:android          # Debug APK
bun run cap:build:android:release  # 签名 Release APK
```

## 环境与签名配置

- 本地开发环境变量可复制 `.env.example` 为 `.env`。
- Android Release 签名配置参考 [`android/keystore.properties.example`](android/keystore.properties.example)，实际 `.keystore` 与 `keystore.properties` 仅保存在本地，不纳入 Git 追踪。
