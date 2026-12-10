<div align="center">

# Excel Merge for DataGrip

**一键将 DataGrip 中多个已打开的查询结果与表视图，合并导出为一份可直接交付的 `.xlsx` 工作簿。**

[![DataGrip](https://img.shields.io/badge/DataGrip-2026.1%2B%20(261.*%20~%20263.*%2B)-000000?logo=datagrip&logoColor=white)](#快速安装)
[![Version](https://img.shields.io/badge/version-1.4.0-3574F0)](#快速安装)
[![Runtime](https://img.shields.io/badge/JBR-Java%2025-ED8B00?logo=openjdk&logoColor=white)](#本地构建与二次开发)
[![Export Engine](https://img.shields.io/badge/Excel-Apache%20POI%20SXSSF-217346?logo=microsoftexcel&logoColor=white)](#核心特性)

[效果预览](#-界面与导出效果) · [核心特性](#-核心特性) · [快速安装](#-快速安装) · [使用指南](#-使用指南) · [开发者指南](#-本地构建与二次开发)

</div>

---

## 为什么做这个插件？

日常在 DataGrip 做跨库对账、多表核查或给业务方出数时，原生导出只能**逐个 Tab 单独导出**，再手动新建 Excel、逐个复制粘贴、调格式、防长数字变科学计数法、顺手记录每张表对应的 SQL……既繁琐又容易出错。

**Excel Merge for DataGrip** 专为这类高频场景打造：

- **一次合并多结果**：同时勾选当前项目内不同数据源、不同 SQL 对话及表/视图的结果 Tab，一键生成单文件多 Sheet 工作簿。
- **开箱即交付的排版**：自动冻结首行、开启筛选、配置表头样式与斑马纹、中英文列宽自适应，并针对长 ID、原生日期与重名表头做防踩坑处理。
- **可追溯的 `Query` 摘要页**：自动在工作簿末尾汇总每个 Sheet 的跳转超链接、来源、行数与精准对应的单条 SQL。
- **零侵入、零额外查询**：只读取网格当前已加载的可见数据，**绝不偷偷重跑 SQL**，并在检测到分页未加载完整或存在未提交修改时主动拦截提醒。

---

## 📸 界面与导出效果

### 1. 导出选择弹窗

左侧按数据源与对话**自然排序**并标注结果数量，自动高亮当前焦点对话；右侧支持关键字筛选、多选批量排序、鼠标拖拽调序、Sheet 名一键切换与重名/非法字符实时冲突预览。

![导出选择弹窗](docs/images/export-dialog.png)

### 2. 生成的 Excel 工作簿效果

左图为自动排版的业务数据工作表，右图为末尾附带的 `Query` 摘要页（支持超链接直达、`SUBTOTAL(9, ...)` 动态汇总与多语句 SQL 精准拆分）。

![Excel 导出效果预览](docs/images/excel-preview.png)

---

## ✨ 核心特性

| 维度 | 特性说明 |
| :--- | :--- |
| **高效筛选与排序** | 左侧数据源与对话支持**自然排序**（支持中文拼音与数字序号，如 `console_2` 在 `console_10` 前；`表 / 视图` 固定置底）、节点结果计数、顶部实时搜索（不丢失隐藏项勾选状态）、一键展开/折叠，以及自动高亮焦点对话与「仅当前对话」快捷按钮。 |
| **灵活编排工作表** | 右侧表格支持关键字过滤、`Alt+Up / Alt+Down` 多选批量上移/下移、**鼠标拖拽行排序**、`Space` 批量勾选；支持在「序号 `1, 2, 3`」与「查询结果名」两种 Sheet 命名模式间一键切换，手动编辑时实时预览非法字符清理与重名编号（如 `订单汇总 (2)`）。 |
| **分析级数据保真** | • **原生日期/时间**（`>= 1900-01-01`）：写入 Excel 原生日期值，支持按年/月/日分层筛选与透视表分组。<br>• **防长数字丢精度**：11～15 位安全整数自动禁科学计数法；含 16 位以上长数字（如订单号、身份证号、高精度小数）时整列自动统一为文本，避免 `VLOOKUP` 错配或 `SUM` 漏算。<br>• **表头规范化**：空白表头自动补名、重复表头自动去重编号，避免创建数据透视表报错。 |
| **SQL 精准溯源** | `Query` 摘要页位于工作簿末尾，包含**可点击跳转的 Sheet 超链接**、数据源/对话、查询结果名、数据行数与 SQL；同批执行多条语句时自动解析语法树（PSI）只提取对应单条语句，合并排版换行并保留 SQL 语法必需换行，超长 SQL 自动分块防单元格截断。 |
| **省心交互细节** | • 自动记忆窗口尺寸、左右分割比例、上次保存目录与全部复选框偏好。<br>• 仅勾选单个对话且未手动改名时，默认文件名自动带入对话名（自动去 `.sql` 与非法字符）；点击路径输入框自动选中文件名主体，直接敲字即可改名。<br>• 后台流式写入（Apache POI `SXSSFWorkbook`）+ 分步进度条（支持中途取消）+ 原子文件替换；导出完成气泡提供「打开文件」与「在文件夹中显示」。 |

---

## 🚀 快速安装

**环境要求**：DataGrip `2026.1` 及以上版本（已验证至 `DataGrip 2026.3.1` / `DB-263.8311.197`）。

1. 获取最新插件包：`dist/excel-merge-datagrip-1.4.0.zip`（或参考下方 [本地构建](#-本地构建与二次开发) 自行打包）。
2. 在 DataGrip 中打开 **Settings → Plugins**，点击右上角齿轮图标选择 **Install Plugin from Disk…**。
3. 选中 `.zip` 安装包并按提示重启 IDE（后续版本更新同样选择新版 ZIP 覆盖安装即可）。

> **推荐快捷键**：打开 **Settings → Keymap**，搜索 `导出查询结果到 Excel`，绑定 `Ctrl+Alt+X`（如与其他快捷键冲突可自定义）。

---

## 📖 使用指南

### 打开入口（任选其一）

- 顶部菜单：**Tools → 导出查询结果到 Excel**（或 `Ctrl+Shift+A` 搜索）
- 查询结果网格工具栏：点击导出图标按钮
- 查询结果网格右键菜单：**导出查询结果到 Excel**

### 常用交互速查

| 操作 | 方式 |
| :--- | :--- |
| 快速定位当前查询对话 | 点击左侧底部 **仅当前对话**（打开弹窗时已自动高亮标注 `· 当前`） |
| 调整 Sheet 导出顺序 | 选中单行或多行后按 `Alt+Up` / `Alt+Down`、点工具栏按钮，或**直接鼠标拖拽行** |
| 批量勾选 / 取消导出 | 选中多行后按 `Space` 空格键 |
| 切换 Sheet 命名方式 | 勾选 / 取消底部的 **用查询结果名作为 Sheet 名**（手动改过的行不受影响） |
| 快速修改导出文件名 | 单击底部「保存到」输入框（自动高亮文件名主体，不含目录与 `.xlsx`），直接输入即可 |

### 导出范围与数据一致性说明

- 插件**只读取结果网格当前已加载的可见列与筛选后的可见行**，不会重新发起数据库查询，也不会自动抓取后续分页。
- 若某结果处于 **分页未完整加载**、**仍在加载**、**存在未提交修改** 或 **包含未完整加载的大字段（LOB）** 状态，弹窗会在状态列明确提示并禁止勾选，避免导出残缺数据。

---

## 🛠 本地构建与二次开发

本项目采用**零外部构建工具链**设计（无需安装 Gradle、Maven 或独立 JDK），直接复用本机 DataGrip 自带的 **JetBrains Runtime 25** 与 **Apache POI**，一条命令即可完成编译、单元测试与打包。

### 一键构建与测试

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
│   ├── resources/META-INF/plugin.xml          # 插件声明、Action 挂载点与版本兼容配置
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

### 跨版本兼容设计（供维护者参考）

- **`plugin.xml`**：仅声明 `since-build="261.24374.56"` 而不锁死 `until-build`，兼容 DataGrip 2026.1+ 后续小版本与大版本更新。
- **`ResultTabs.gridFromContent`**：针对 DataGrip 2026.3 将 `ScriptingClientDataConsumer.getDataGrid(Content)` 迁移至 `com.intellij.database.grid.impl.ScriptingClientDataConsumerImpl` 的内部变更，采用运行时反射探测 + `GRID_KEY` 兜底，保证同一 JAR 包在 2026.1～2026.3+ 均可稳定运行。
