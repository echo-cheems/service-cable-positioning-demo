# Service Cable Positioning Demo

`Service Cable Positioning Demo` 是一个基于 `Spring Boot + JDBC + 原生 HTML/JavaScript` 的电缆标签定位演示项目。系统提供地图可视化、电缆段查询、EPC 映射导入、标签坐标上传与位置维护等能力，适合用作业务演示、课程展示或简历项目。

## 功能概览

- 地图页展示电缆、分段几何和标签位置
- 支持按分段查看详情和标签信息
- 支持上传 `EPC` 映射 Excel
- 支持上传标签坐标 Excel，并按时间戳进行增量更新
- 使用达梦数据库保存 EPC 映射和标签位置数据
- 启动后自动托管静态页面和 REST API

## 技术栈

- Java 8
- Spring Boot 2.7
- Spring Web
- Spring JDBC
- Apache POI
- Dameng JDBC Driver
- HTML / CSS / JavaScript
- Leaflet

## 项目结构

```text
.
├─ src/main/java/com/demo/nanwang
│  ├─ NanwangWebApplication.java
│  ├─ WebController.java
│  ├─ ServiceCablePositioningController.java
│  ├─ EpcMappingRepository.java
│  └─ CableTagPositionRepository.java
├─ src/main/resources
│  ├─ application.properties
│  ├─ application-example.properties
│  └─ static/service-cable-positioning
│     ├─ index.html
│     ├─ config.html
│     ├─ epc-mapping.html
│     ├─ js/
│     ├─ vendor/
│     ├─ assets_map/
│     └─ project-data.js
└─ docs/sample-data
   ├─ Cable-EPC.xlsx
   ├─ Upload.xlsx
   ├─ Upload2.xlsx
   └─ Upload3.xlsx
```

## 接口说明

- `GET /`：跳转到地图主页
- `GET /service-cable-positioning/api/health`：健康检查
- `GET /service-cable-positioning/api/bootstrap`：加载地图、电缆和标签初始化数据
- `GET /service-cable-positioning/api/cables`：查询电缆列表
- `GET /service-cable-positioning/api/segment/{segmentId}`：查询指定分段详情
- `POST /service-cable-positioning/api/epc-mappings/upload`：上传 EPC 映射 Excel
- `POST /service-cable-positioning/api/tag-positions/upload`：上传标签坐标 Excel
- `POST /service-cable-positioning/api/segment/update_name`：更新分段所属电缆名称
- `POST /service-cable-positioning/api/tag_location/update`：更新标签位置

## 本地运行

### 1. 准备环境

- JDK 8
- Maven 3.6+
- 达梦数据库实例
- 可选：MinGW `g++`，用于编译原生 C++ 逻辑模块

### 2. 配置数据库

推荐通过环境变量覆盖默认值：

```powershell
$env:DM_DB_URL="jdbc:dm://127.0.0.1:5236"
$env:DM_DB_USERNAME="SYSDBA"
$env:DM_DB_PASSWORD="PassiveIot2026"
```

也可以参考 `src/main/resources/application-example.properties` 自行准备本地配置。

### 3. 启动项目

```powershell
mvn spring-boot:run
```

启动后访问：

```text
http://localhost:8080/
```

## 可选原生 C++ 逻辑

项目中已经把一部分纯逻辑和数据库访问抽成了独立 C++ 模块，位于 `native/logic_engine.cpp`，当前覆盖：

- 折线长度计算
- 分段展示折线拼接与去重
- 时间戳新旧比较
- 达梦数据库 ODBC 读写桥接

编译命令：

```powershell
.\native\build-native.ps1
```

编译成功后，设置环境变量让 Java 优先调用原生模块：

```powershell
$env:SERVICE_CABLE_NATIVE_EXE="$PWD\native\build\native_logic.exe"
```

如果需要让原生模块直接连接达梦数据库，还需要同时设置数据库环境变量：

```powershell
$env:DM_DB_URL="jdbc:dm://127.0.0.1:5236"
$env:DM_DB_USERNAME="SYSDBA"
$env:DM_DB_PASSWORD="PassiveIot2026"
```

如果没有设置这个环境变量，系统会自动回退到 Java 实现。

## 示例数据

根目录中的示例 Excel 已整理到 `docs/sample-data/`：

- `Cable-EPC.xlsx`：EPC 映射样例
- `Upload.xlsx` / `Upload2.xlsx` / `Upload3.xlsx`：标签上传样例

## 发布建议

- 不要提交真实数据库账号密码
- `target/` 等构建产物应加入忽略列表
- 如需公开仓库，建议补充系统截图与接口调用示例

## License

This project is provided for demo and learning purposes.
