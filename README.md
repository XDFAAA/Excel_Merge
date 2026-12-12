<div align="center">

# Excel Merge for DataGrip

**一键将 DataGrip 中多个已打开的数据源对话或 SQL 脚本查询结果，合并导出为一份可直接交付的 `.xlsx` Excel 工作簿。**

[![DataGrip](https://img.shields.io/badge/DataGrip-2026.1%2B%20(261.*%20~%20263.*%2B)-000000?logo=datagrip&logoColor=white)](#快速安装3-步上手)
[![Release](https://img.shields.io/badge/version-1.4.2-3574F0)](https://github.com/XDFAAA/Excel_Merge/releases/latest)
[![Download](https://img.shields.io/badge/Download-GitHub%20Releases-217346?logo=github&logoColor=white)](https://github.com/XDFAAA/Excel_Merge/releases/latest)

[快速安装](#-快速安装3-步上手) · [效果预览](#-界面与导出效果) · [核心亮点](#-核心亮点) · [使用指南](#-使用指南) · [常见问题](#-常见问题) · [开发者指南](#-开发者指南)

</div>

---

## 为什么做这个插件？

日常在 DataGrip 做跨库对账、多表核查或给业务方出数时，原生导出只能**逐个结果页单独导出**，再手动新建 Excel、逐个复制粘贴、调列宽格式、防长订单号变成科学计数法、顺手记录每张表对应的 SQL……既繁琐又容易出错。

**Excel Merge for DataGrip** 帮你一步到位：

- **一次合并多张结果表**：同时勾选不同数据源、不同已打开对话与 SQL 脚本的查询结果，一键生成单个多 Sheet 的 Excel 文件（自动过滤表/视图标签页，聚焦查询结果）。
- **导出即可直接发给业务方**：自动冻结首行、开启筛选、配色表头与斑马纹、中英文列宽自适应，长数字/日期不乱码。
- **自带可追溯的 `Query` 目录页**：在工作簿末尾自动生成目录，包含每张 Sheet 的直达超链接、来源库、行数以及精准对应的 SQL。
- **只读当前数据，不偷偷重跑 SQL**：绝不会再次查询数据库；如果发现分页没加载完或有未提交修改，会主动提醒拦截。

---

## 🚀 快速安装（3 步上手）

> **普通用户提示**：只需要下载安装包（`.zip`）即可使用，**不需要下载源代码，也不需要敲任何命令**。

**适用版本**：DataGrip `2026.1` 及以上版本（已验证至 `DataGrip 2026.3.1`）。

1. **下载安装包**：前往 [**GitHub Releases 页面**](https://github.com/XDFAAA/Excel_Merge/releases/latest)，下载最新版本的 `excel-merge-datagrip-x.x.x.zip` 文件（**无需解压**）。
2. **安装插件**：打开 DataGrip → **Settings（设置）→ Plugins（插件）** → 点击右上角齿轮图标 `⚙` → 选择 **Install Plugin from Disk...（从磁盘安装插件）**。
3. **重启生效**：选中刚下载的 `.zip` 文件，按提示重启 DataGrip 即可。

> **推荐快捷键**：在 **Settings → Keymap（快捷键）** 中搜索 `导出查询结果到 Excel`，绑定 `Ctrl+Alt+X`（可按个人习惯修改）。

---

## 📸 界面与导出效果

### 1. 导出选择弹窗

左侧按数据源与查询窗口自动排序并显示结果数量，高亮你当前正在看的窗口；右侧支持关键字搜索、多选调序、鼠标直接拖拽排序，以及自定义 Sheet 名称与重名提示。

![导出选择弹窗](docs/images/export-dialog.png)

### 2. 生成的 Excel 工作簿效果

左图为自动排版好的业务数据表，右图为末尾自动附带的 `Query` 目录与 SQL 溯源页（支持点击超链接跳转、动态汇总行数）。

![Excel 导出效果预览](docs/images/excel-preview.png)

---

## ✨ 核心亮点

| 维度 | 特性说明 |
| :--- | :--- |
| **高效筛选与定位** | 左侧按数据源展示所有已有查询结果的已打开对话与 SQL 脚本（自动过滤表/视图标签页），支持自然排序（中文拼音与数字序号，如 `console_2` 排在 `console_10` 前）、顶部实时搜索（不丢勾选状态）、一键展开/折叠，以及自动高亮当前窗口与「仅当前对话」快捷筛选。 |
| **自由编排 Sheet** | 右侧表格支持关键字过滤、`Alt+Up / Alt+Down` 批量上下移、**鼠标直接拖拽排序**、`Space` 批量勾选；支持在「序号 `1, 2, 3`」与「查询结果名」两种命名方式间一键切换，改名时实时提示重名与非法字符清理。 |
| **数据保真不踩坑** | • **原生日期/时间**（`>= 1900-01-01`）：写入 Excel 真日期格式，方便直接按年/月/日筛选与做数据透视表。<br>• **防长数字变形**：11～15 位整数自动禁止科学计数法；含 16 位以上长数字（如订单号、身份证号）时整列自动存为文本，防止精度丢失或 `VLOOKUP` 错配。<br>• **表头自动规范**：空白表头自动补名、重名表头自动编号，避免建透视表报错。 |
| **SQL 精准溯源** | 工作簿末尾自动生成 `Query` 摘要页，包含**可点击跳转的 Sheet 超链接**、数据源/窗口名、结果名、数据行数与 SQL；同一窗口一次执行多条 SQL 时，能精准只提取当前结果对应的那一条语句。 |
| **省心交互细节** | 自动记住窗口大小、保存目录与勾选偏好；只选单个窗口时自动用窗口名当默认文件名；点击路径框自动全选文件名主体方便直接改名；导出完成弹出提示支持「打开文件」与「在文件夹中显示」。 |

---

## 📖 使用指南

### 打开方式（任选其一）

- 顶部菜单：**Tools → 导出查询结果到 Excel**（或按 `Ctrl+Shift+A` 搜索）
- 查询结果工具栏：点击导出图标按钮
- 查询结果右键菜单：**导出查询结果到 Excel**

### 常用快捷操作

| 想要做什么 | 操作方式 |
| :--- | :--- |
| 只看当前窗口的查询结果 | 点击左侧底部 **仅当前对话**（打开弹窗时已自动高亮 `· 当前`） |
| 调整 Sheet 排列顺序 | 选中单行或多行后按 `Alt+Up` / `Alt+Down`、点工具栏按钮，或**直接鼠标拖拽** |
| 批量勾选 / 取消勾选 | 选中多行后按空格键 `Space` |
| 切换 Sheet 命名方式 | 勾选 / 取消底部的 **用查询结果名作为 Sheet 名**（手动改过名的不受影响） |
| 快速修改导出文件名 | 单击底部「保存到」输入框（自动选中文件名主体，不含目录与 `.xlsx`），直接打字即可 |

### 数据一致性说明

- 插件**只读取结果网格当前已加载的可见列与筛选后的可见行**，不会重新执行 SQL，也不会自动拉取后续分页。
- 如果某张结果表处于 **分页未加载完整**、**仍在加载中**、**有未提交修改** 或 **存在未加载的大字段（LOB）** 状态，弹窗会在状态列标红提示并禁止勾选，避免导出不完整的数据。

---

## ❓ 常见问题

**Q：安装后 DataGrip 提示“无法更新插件 / 无法确定安装来源”怎么办？**  
A：这是新版 DataGrip 对“从本地磁盘安装插件”的正常安全提醒，**不影响插件正常使用**。点击提示框右上角 `⋮` 选择不再显示即可。后续版本升级只需重新下载新版 `.zip` 覆盖安装。

**Q：从旧版（`v1.3.x` 及之前）升级到 `v1.4.0+` 需要注意什么？**  
A：为配合上架 JetBrains 官方插件市场，`v1.4.0` 起启用了正式插件 ID（`io.github.xdfaaa.excelmerge`）。如果之前装过旧版离线包，建议先在 **Settings → Plugins** 中卸载旧版，再安装新版 `.zip`。

---

## 🛠 开发者指南

<details>
<summary>仅限需要修改源码、自行重新编译打包的开发者展开查看（普通用户无需操作）</summary>

### 零依赖一键构建与测试

本项目无需安装 Gradle、Maven 或独立 JDK，直接复用本机 DataGrip 自带的 **JetBrains Runtime 25** 与 **Apache POI**，在 PowerShell 中一条命令即可完成编译、单元测试与打包：

```powershell
# 自动探测本机最新 DataGrip 安装目录，编译 + 运行全部单元测试 + 生成安装包
.\build.ps1

# 指定自定义 DataGrip 安装路径
.\build.ps1 -DataGripPath 'D:\Apps\DataGrip 2026.3.1'

# 仅编译打包（跳过单元测试）
.\build.ps1 -SkipTests
```

构建产物输出至 `dist/excel-merge-datagrip-<version>.zip`。

### 源码结构一览

```text
Excel_Merge/
├── build.ps1                                  # 一键编译、单测与 POSIX ZIP 打包脚本
├── src/main/
│   ├── resources/META-INF/
│   │   ├── plugin.xml                         # 插件声明、Action 挂载点与版本兼容配置
│   │   └── pluginIcon.svg                     # 40x40 插件市场图标
│   └── java/local/excelmerge/
│       ├── ExportResultsAction.java           # Action 入口、后台分步快照与导出任务调度
│       ├── ExportDialog.java                  # 导出主弹窗、ResultsModel、多选/拖拽排序与文件名推荐
│       ├── ScopeFilterPanel.java              # 左侧数据源/对话树（自然排序、计数、搜索、焦点定位）
│       ├── ExportPreferences.java             # PropertiesComponent 用户偏好持久化
│       ├── ResultTabs.java                    # DataGrid 发现、跨版本 API 适配与单元格值标准化
│       ├── ResultQuery.java                   # 基于 SQL PSI 的多语句精准拆分与格式化
│       ├── SheetNameRules.java                # Excel 31 字符/保留名/重名清理与冲突检测规则
│       └── WorkbookWriter.java                # SXSSFWorkbook 流式写入、样式排版与 Query 摘要页生成
└── src/test/java/local/excelmerge/
    ├── TestRunner.java                        # 轻量零依赖单测运行器
    ├── ResultsModelTest.java                  # 排序、过滤、命名切换、拖拽与文件名推导测试
    ├── SheetNameRulesTest.java                # Sheet 名称清理、截断与去重边界测试
    └── WorkbookWriterTest.java                # 日期、长数字防丢精度、表头去重与 Query 页写入测试
```

### 跨版本兼容设计

- **`plugin.xml`**：仅声明 `since-build="261.24374.56"` 而不锁死 `until-build`，兼容 DataGrip 2026.1+ 后续小版本与大版本更新。
- **`ResultTabs.gridFromContent` / `isContentAlive`**：针对 DataGrip 2026.3 的两项架构变更——① `intellij.database.grid.impl` 设为内部模块（`visibility="internal"`），② 统一输出工具窗口（`DatabaseOutputToolWindowService`）切换对话时会将非当前对话的 `Content` 临时从 `ContentManager` 摘除导致 `content.isValid()` 为 `false`——改用公开模块 `intellij.grid.impl` 的 `GridMainPanel` / `DataGridContainer` 组件树提取 `DataGrid`，并以 `!Disposer.isDisposed(content)` 判断结果标签存活，同时在 `addGrid` 中仅保留 `ConsoleGridDataHookUp`（过滤表/视图标签页），保证 2026.1～2026.3+ 均可稳定识别所有已打开对话与脚本的查询结果。

</details>
