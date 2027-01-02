# 翻译巡检

主仓库的 Translation Watch 每天北京时间 06:17 定时触发。首次运行检查存量，后续以最近一次成功的定时运行为基准。失败的运行和手动预览不推进基准。

- 默认分支提交未变时，直接跳过检出。仅提交业务代码时，比较资源和规则的 Git 对象，跳过资源解析和 Issue 操作。
- 检查范围包括 main、nonRoot 和 root 的普通 values 目录和语言目录，以及巡检脚本、工作流和[翻译约定](../../docs/localization-guidelines.md)。语言列表从 main 自动发现，地区译文可回退到通用语言，例如繁简中文可共享 values-zh。
- 检查 string 和 string-array，按资源键合并语言。缺译统计排除项目梗、共享符号、单位、固定名称、存储值和不可翻译资源。格式参数、模板标记、空白项和选项数量另外检查。搜索别名允许不同语言提供不同数量的词条。
- 原文变更而译文未动时只提示复核。更新译文后对应提示消失。如果整批均已确认，可勾选跟踪单中的复核框，下次资源或规则变化时生效。固定名称差异也需人工判断。巡检无法判断翻译语义是否准确。

## 跟踪单

首次发现问题才创建 Issue。定时运行串行执行，分页查找 GitHub Actions 机器人发布且带专用标记的跟踪单，包括已关闭的单。清单相同不会写入、评论或重开人工关闭的单。清单变化时更新原单，清零自动关闭，复发时重开。请保留正文中的隐藏标记，讨论放在评论区。

发现重复跟踪单、状态损坏、资源解析或接口调用失败时，工作流报错。先检查运行记录，修复后等待下次定时运行。不要手工复制机器人跟踪单。

正文最多展示 80 项。完整 JSON 在对应运行的 translation-report 附件中保留 30 天。资源路径按 来源集/类型/名称 表示，例如 main/string/title 对应 app/src/main/res/values*/ 下名为 title 的字符串。

## 只读预览

在 Actions 中手动运行 Translation Watch，可以比较当前分支和最近成功的定时快照。预览不读取跟踪单中的历史复核项，也不写 Issue。使用 Python 3.11 或更高版本可在仓库根目录检查当前快照和运行单元测试。

```sh
python3 -B scripts/ci/translation_watch.py --report translation-report.json
python3 -B -m unittest discover -s scripts/ci -p 'test_translation*.py'
```

本地比较时可传入 `--previous` 指定旧快照根目录。生成的 JSON 仅供本地核对，无需提交。
