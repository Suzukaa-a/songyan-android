# 更新日志 · Changelog

## 未发布

### 新增

- 「输入选项」新增「上屏后提示撤销」（默认关闭）：开启后中文词句上屏时候选栏（含联想预测时）会短暂显示「撤销」按钮，点按即可撤回刚才上屏的内容并恢复原拼音重新选词（密码框与关闭个性化学习的输入框不显示）。
- 「输入选项」新增「上滑删除键清空输入」（默认关闭）：打字时在删除键上向上滑即可清空尚未上屏的内容。
- 「键盘外观」新增「粘贴外观 JSON」导入和「复制 JSON」导出，可以直接粘贴分享的外观文本。
- 9 键、14 键与 18 键支持中英混输。
- 应用内自带最新「松烟拼音」版本号：若已安装的松烟拼音低于推荐版本，设置首页顶部会给出更新建议卡片，可一键更新或暂不提示。
- 设置首页「内容」下新增「词库」页，整合「松烟拼音热词库」与「自定义词库」，支持手动更新、停用以及默认关闭的后台自动同步。
- 使用松烟拼音时，「输入选项」新增专属「滑行输入」（默认关闭）：在 26 键（含九键切出的英文页）上连滑字母即可输入全拼、双拼（小鹤 / 自然码 / 微软）或英文，支持智能连续组词、自动补空格、备选替换与轻点退格整词撤销；与「横滑移动光标」互斥，空格拖动移动光标保持可用。
- 「常用语与剪贴板」支持自定义剪贴板历史「条目上限」（10–200 条，默认 20 条）。
- 「松烟拼音设置」中新增「粤语词库」开关（默认关闭），开启后用拼音或双拼可直接输入常见粤语字词。
- 「添加输入方案」与初次引导的推荐列表首位新增「松烟拼音」，点按即可下载安装。
- 安装松烟拼音后，在输入方案详情页新增专属「松烟拼音设置」页面：提供四档智能模型性能滑块（关闭 / 轻量 / 均衡 / 激进）与独立的「上屏联想预测」开关（切换时先检查本地已有模型，仅在缺少文件时弹窗确认并按需下载），同时隐藏通用的「语法与语言模型」页面避免混淆；并可直接调整简繁输出、11 组模糊音、中英混输、表情与颜文字、标点及日期时间快捷输入，且与手写自定义配置互不覆盖。
- 剪贴板快捷粘贴新增支持图片、动图、视频等富媒体内容：在支持图片输入的聊天或编辑框中，候选栏工具区会显示快捷粘贴胶囊，点按即可直接发送或插入。
- 设置首页与搜索新增「语法与语言模型」独立入口，输入方案详情页收拢为单行入口：直接展示已安装模型与清晰名称，支持从本地文件或链接导入、选择与删除模型，支持顶部切换同方案的输入方式并一键应用到全部输入方式；「上屏联想预测」可单独关闭。
- 「键盘布局」里可以自己决定 14 键、18 键和 9 键哪几个编码合用一个键：在按键「点按时」的「编码」里填写，标题只管显示；导入的布局也一样。编码只能是英文字母、数字或半角符号；不合规的编码和重复的编码会标出来，改好之前不能保存；比原来少了的编码会提示，「我的键盘」也会写明输入方案缺哪个键。

### 改进

- 升级松烟拼音 26 键与 9 键核心解码引擎：按键打字响应更快，9 键左栏拼音排序、首屏单字与退格体验更自然，并支持实时简繁与表情切换、光标移动和长按忘词，同时内置日期、时间、星期与大写金额快捷输入。
- 「松烟拼音设置」新增已下载模型空间占用展示、「清除已下载模型」与「手动管理模型」入口，切换性能档位或关闭时自动清理不再使用的旧模型文件，且「语法与语言模型」页支持查看与删除已导入的语言包。
- 「键盘外观」新增应用内「编辑当前外观」页面，可直接调整浅色/深色配色、纯色或渐变背景、按键圆角/描边/阴影、内缩间距与字号字重并实时预览；同时移除「在网页上编辑外观」入口，保留外观文件与剪贴板 JSON 导入导出。
- 滑行输入末尾冲出字母区（如划到换行、空格或屏幕边缘抬手）时不再丢失整笔输入或被末尾轨迹拖偏，同时减少短划起步时误闪长词。
- 松烟拼音纠错新增全拼末位 `-ian`/`-ain` 换位（如 `jintain` →「今天」）与自然码、微软双拼支持；英文模式拼错单词时，候选栏会补充相近拼写建议供点按替换。
- 使用松烟拼音时，即使未开启语言模型，在 26 键打字误触相邻按键（如把「比如」`bi ru` 按成 `bi eu`）也能结合按键落点自动纠错，不影响正常拼写与中英混输。
- 9 键左侧常用标点改为四行无分割整卡样式（`，。？！`），分类符号页将「返回」移至空格右侧以便顺手返回，并完善边距与按钮样式。
- 单手模式支持直接在侧边空白区拖动实时调节宽度，按键与候选栏字号也会随键盘宽度同步缩放。
- 「输入选项」的键盘高度下限放宽至 60%，键盘上直接拖动调节同样可缩至更低高度。
- 「左滑删除键选择文字」支持随滑动速度与距离渐进加速，向右回拉仍按单字微调。
- 任意包含完整 26 个字母的自定义布局现均可正常显示双拼提示；在「键盘布局」编辑器里可以直接点按、移动或删除自带的分词、上档和退格键。
- 错键纠正现与语言模型整句重排衔接，改善 `t` 与 `y` 等邻键误触后的候选表现；退格后也会继续启用语言模型重排。
- 松烟拼音打字更快，长句时尤其明显；邻近按键打错时的纠正更准确，选中纠正后的词不再把打错的拼音记进用户词库。
- 「输入选项」中的「底部留白」上限提高至 96 dp。
- 滑行输入不再限制 26 键，14 键、18 键与自定义字母布局均可使用（9 键中文不支持，切出的 26 键英文页仍支持），支持边滑边出候选并放宽轨迹容差，改为单次提交减少快速连滑时的候选卡顿。
- 在键盘快捷设置里点按「键盘高度」，现在可直接在键盘本体顶部上下拖动实时缩放高度。
- 滑行输入不再自动上屏，改为连续拼写并支持按退格键逐笔撤销。
- 「输入选项」的键盘高度改为 80%–125% 连续调节，支持实时拖动预览，快捷设置中调整也会立即生效。
- 「页面库」可以直接编辑内置页面并一键恢复默认，编辑数字九宫格时新增整页实时预览。
- 英文模式输入单词后按回车或标点结束，以及中文模式下按回车上屏的英文词，现在也会本地记忆。
- 移除了「松烟拼音设置」中的模糊音开关。
- 「输入选项」中的「底部留白」默认改为「自动」：在未提供系统抬高栏的全面屏手势设备上自动补足舒适的底部高度，弹窗内可直接切换「自动」或手动高度，标准系统导航栏与横屏下保持紧凑。
- 优化设置界面体验：「输入选项」将平板与折叠屏设置收拢至「大屏与拆分」子页，隐藏未开启时的单手宽度，合并「松开时振动」至「按键反馈」，在「双拼提示」行显示当前状态；「键盘外观」顶部新增实时配色预览；设置搜索支持自动定位并高亮目标项，按返回键先退出搜索；「试打」页自动聚焦弹出键盘；首次导入松烟拼音时默认仅勾选全拼 26 键并折叠双拼选项，点按「开始使用」后自动收起提示卡片。
- 优化键盘与面板细节：增强语言切换键当前语言对比度并在英文模式空格键显示「English」；网址输入框保留常用「.」「/」键；密码输入框移除顶行重复数字提示并隐藏剪贴板与表情按钮；优化单手模式还原图标、快捷输入侧栏间距与剪贴板空状态按钮样式。
- 英文模式下输入的完整单词以及中文模式下点选的英文词现在会本地记忆并在补全和滑动输入中优先出现，同时保持不记录密码框和关闭个性化学习的输入框。
- 大幅提升端侧语言模型在手机 CPU 上的多线程与向量推理速度，且不增加额外内存占用。
- 优化快速连打与长按退格时的端侧语言模型响应速度，调优松烟拼音中英混输默认权重，日常英文词与缩写在中文输入时更容易排在前面。
- 「大屏两侧留白」现作用于整个键盘区域（包含候选栏、工具栏、剪贴板面板、符号与表情面板、工具面板和键盘切换菜单），不再只缩进按键本身，视觉对齐更一致。
- 改进语言模型（`.sylm`）的整句纠错与推理效率：新增复用缓存的局部微创补全与零误伤破音节/多键/换位/漏键修复，轻量、均衡与激进档均可受益；同时优化上屏上下文缓存复用与前缀候选重排范围，进一步降低打字与上屏延迟。
- 彻底移除「错键纠正」开关并停止向输入方案注入邻键纠错配置，避免误抢准确输入的首选候选并显著降低打字延迟；同时移除「输入选项」中通用的「纠错与联想」入口，正在使用松烟拼音时也不再重复显示简繁等方案开关。
- 大幅降低输入方案与语法模型的本地存储占用：多版本间共享已编译词库、不再在保存设置时重复复制语法模型，并更快清理已删除方案的回收空间，同时缩短保存等待时间。
- 重构「我的键盘」与「添加键盘」交互：主列表合并展示已添加键盘，不再为未添加的输入方式留空分组和重复的「添加键盘」按钮；点击单一「添加键盘」入口可按输入方式一次多选添加多个布局。
- 改进语法模型（`.sygr`）的整句打分与语言模型（`.sylm`）的推理速度与整句候选重排，均衡与激进档采用同步置信度门控生成，候选显示后不再突然跳变，连续输入长句时的首选准确率更高。
- 正在使用松烟拼音时，设置首页「键盘」分区与设置搜索新增「松烟拼音设置」直达入口，「松烟拼音设置」顶栏新增快捷「保存」按钮。

### 修复

- 修复万象拼音不能使用 9 键的问题；带声调词库在 9 键左栏与 14 键、18 键的读音栏里，同一拼音只列一次，点按后包含所有声调的字词。
- 修复更新带语法模型的输入方案后，键盘可能继续使用旧语法模型的问题。
- 修复「输入方案」把用不了的键盘显示为正在使用的问题，现在会写明用不了，并可以移除。
- 修复松烟拼音两字词首屏被单字打断、常用三四字简拼（如 `yyds`、`xswl`、`sjh`）被误纠错以及纯拼音被英文补全干扰的问题。
- 修复快速连续打字时候选栏频繁闪动的问题，并提升中英混输（含常见英文缩写与轻微拼错）及 26 键、9 键错键纠错的准确度。
- 修复在「松烟拼音设置」性能档位为「关闭」时手动导入并选中语言模型后，整句重排未生效的问题。
- 修复 9 键键盘「符」键上角标 `0` 只能长按输入、上下滑动手势不响应的问题。
- 修复「词库」中更新「松烟拼音热词库」时在 Android 13 及以上设备上始终提示「热词库签名校验未通过」的问题。
- 修复使用特大字号或较窄候选内边距时，候选栏首位高亮胶囊无法贴合字体高度与宽度的问题。
- 修复自定义折叠布局（如复制并编辑的 14 键或自定义合并 9 键）搭配内置输入方案时一直卡在「正在准备…」的问题；修复低键盘高度下角标与双拼提示拥挤的问题，并支持「粘贴外观 JSON」自动去除代码块包裹且导入失败时保留编辑内容。
- 修复 9 键选定拼音或连打时偶发吞候选、少字的问题。
- 修复复制并自定义多编码布局（如 14 键副本）后在「我的键盘」里一直卡在「正在准备…」的问题。
- 修复使用 9 键、14 键或 18 键布局时，更新应用或重载输入方案后按键直接输出数字或无法拼写的问题。
- 修复切换到其他输入方案后，键盘切换菜单与「我的键盘」会把未添加键盘的输入方式全部列出的问题。
- 修复滑行输入在快速连续输入时偶尔丢掉后一段滑行、英文滑行后接着点字母会和上一个词连在一起、长距离滑行识别变差，以及点按时手指略微滑开被当成滑行的问题；全拼滑行现在也能用 lue、nue 拼法，首次滑行不再卡顿。
- 修复键盘重新载入后英文记忆丢失最近学到的词、记住的词较多后不再保存，以及滑行认错的英文词被记住的问题。
- 修复热词库更新时遇到存储空间不足或新词库无法使用，可能损坏词库或改用内置输入方案的问题。
- 修复大屏展开多行候选时末行未填满且停止继续加载导致看似没有更多候选的问题，并修复在键盘高度拖动界面按返回键会直接收起整个键盘、快捷设置「键盘高度」未显示百分比，以及热词库同步与自定义词库叠加时的偶发冲突。
- 修复删除已上屏文字或移动光标后，重新输入相同读音时候选异常的问题。
- 修复在 Telegram 等聊天软件中点按发送后，刚发出的文字在输入框内短暂滞留卡顿的问题。
- 修复切换深浅色模式后重置英文输入状态、连续输入大写字母误触大写锁定，以及无输入方案时点按键盘「设置」未直达「添加输入方案」的问题。
- 修复英文模式下在聊天框、搜索框或切换输入框后无法显示英文词库补全，以及部分输入框首字母丢失补全的问题（密码框与关闭个性化学习的输入框仍保持不显示且不学习）。
- 修复中文输入完整英文单词时可能被误纠错为汉字、多音节错键无法修复，以及部分输入框隐藏光标前文本时清空语言模型上下文的问题。
- 修复上屏联想预测在粤语等生僻字后可能出现乱码方块的问题。
- 修复「松烟拼音设置」中简繁输出、标点与配对符号选项在英文等较长文案下换行断词、按钮高度不齐的问题。
- 修复复制图片后在微信、笔记、浏览器等未声明富媒体类型的输入框，或剪贴板带 `image/*` / `text/uri-list` / 混合 HTML 类型时，工具栏不显示图片快捷粘贴胶囊的问题。
- 修复中英混输默认权重，搭配新版松烟拼音（v1.0.1）时输入英文单词不再被纠错中文挤到后面。
- 修复实体键盘操作并经过非输入框界面后，再进入中文输入框会停留在英文模式的问题。
- 下载松烟拼音等滚动更新方案完成后会立即切到「正在导入…」，不再在下载进度末尾停留直到部署完成。
- 词表位于子目录（如松烟拼音的 `dicts/`）的输入方案现在会正确识别为中文输入法，语言切换键显示「中/英」。
- 键盘内切换菜单与布局页不再把松烟拼音的「松烟双拼·小鹤」误显示为「内置小鹤双拼」。

- 「我的键盘」里没在使用的输入方案也会列出 14 键、18 键和 9 键，还没准备好的显示「正在准备…」，不再只显示 26 键。
- 万象拼音等输入方案在「添加键盘」里重新有标准 26 键，不再只剩带数字和符号键的 26 键。
- 在「启用松烟」或首页下载的输入方案需要语法模型时，下载完成后也会提示并可一键下载模型，不再只在「输入方案」页提示；已经导入过的模型不再重复提示。
- 抖音直播间评论框等自绘输入框不再锁在英文，可以用语言切换键切到中文输入。
- 单独启用语言模型（`.sylm`）连打整句时，会生成多个整句候选参与重排，不再被跳过。
- 编辑面板长按方向键或删除键不再错位触发相邻按键，移动光标后也会清除残留的联想词让工具栏恢复显示。

### New

- Added "Post-commit undo" in Input Options (off by default): when enabled, committing a multi-character Chinese composition briefly shows an "Undo" button in the candidate bar (including alongside predictions) to revert the text and restore the original spelling (hidden in password and no-personalized-learning fields).
- Added "Swipe up on Delete to clear input" in Input options (off by default): swipe up on Delete while composing to discard uncommitted input.
- Added "Paste appearance JSON" import and "Copy JSON" export in Keyboard appearance so shared appearance JSON can be imported directly from the clipboard.
- Added mixed English input support on 9-key, 14-key, and 18-key layouts.
- Bundled the recommended Songyan Pinyin version in the app: when an older Songyan Pinyin is installed, Settings Home now displays an update suggestion card at the top with one-tap Update and Not now options.
- Added a "Dictionaries" page under Content in Settings combining Songyan Pinyin hotwords and custom dictionaries, with manual updates, a disable toggle, and opt-in background auto-sync (off by default).
- Added Songyan Pinyin–exclusive "Glide typing" in Input options (off by default, shown while Songyan Pinyin is active): trace across letters on 26-key layouts to type full pinyin, double pinyin (Xiaohe / Ziranma / Microsoft), or English with automatic spacing, alternate-word replacement, and single-tap Backspace word undo; mutually exclusive with "Swipe across keys to move cursor", while spacebar cursor drag stays available.
- Added a customizable "History limit" (10–200 items, default 20) for clipboard history in Phrases and clipboard.
- Added a Cantonese lexicon toggle in Songyan Pinyin settings (off by default) so you can type everyday Cantonese words and phrases with full pinyin or double pinyin.
- Pinned Songyan Pinyin (松烟拼音) at the top of the recommended input schemes in onboarding and Add input scheme.
- Added a dedicated Songyan Pinyin settings screen on the input scheme detail page (shown only for Songyan Pinyin) featuring a 4-tier smart model performance slider (Off / Light / Balanced / Aggressive) and an independent Next-word prediction toggle (reusing locally installed files and asking before downloading missing models) while hiding the generic Grammar & Language Models pages to avoid confusion, alongside Simplified/Traditional output, 11 fuzzy pinyin pairs, mixed English, emoji & kaomoji, punctuation, and date/time shortcuts without touching hand-edited custom files.
- Clipboard quick-paste chips now also support rich media (images, GIFs, and videos) in editors that accept media content via `commitContent`.
- Settings home and search now have a top-level Grammar & Language Models page (replacing the repetitive per-method list on input scheme pages): installed models appear inline with readable names, users can import models from local files or links, switch input methods via top chips, apply choices to all methods at once, and toggle Next-word prediction independently.
- In Keyboard layouts you can choose which codes share a key on 14-, 18- and 9-key layouts: fill in Codes under a key's tap action, while its title only sets what it shows; imported layouts work the same way. Codes must be letters, digits or half-width marks; invalid or repeated codes are named and block saving until fixed, codes dropped from the original are pointed out, and My Keyboards says which keys an input scheme is missing.

### Improved

- Upgraded Songyan Pinyin's 26-key and 9-key core decoder for faster keystroke response, cleaner 9-key spelling rail ranking, first-page single-character access, smoother Backspace handling, live Simplified/Traditional and emoji switching, caret movement, long-press word forgetting, and built-in date/time/weekday/RMB shortcuts.
- Added downloaded model storage size, "Clear downloaded models", and a "Manage models manually" entry in Songyan Pinyin settings, automatic cleanup of unused downloaded models when switching or turning off performance tiers, and language pack listing and deletion in Grammar & Language Models.
- Added an in-app "Edit current appearance" screen in Keyboard appearance with live preview for light/dark colors, solid or gradient backgrounds, key corner radius/border/shadow, insets, and text size/weight, replacing the "Edit appearance on the web" link while keeping JSON file and clipboard import/export.
- Glide typing no longer drops or skews the stroke when your finger overshoots past the letter keys onto Return, Space, or the screen edge, and short initial drags are less likely to flash unrelated long words.
- Expanded Songyan Pinyin typo correction with trailing `-ian`/`-ain` transposition repair (such as `jintain` → "今天") and Ziranma and Microsoft Shuangpin support; in English mode, mistyped words now surface close spelling suggestions to tap and replace.
- With Songyan Pinyin, neighboring-key typos on 26-key layouts (such as typing `bi eu` for `bi ru`) are now corrected using touch position even when the language model is off, without affecting normal spelling or mixed English input.
- Styled the 9-key left quick-punctuation column as a unified 4-row card (`，。？！`), moved Return to the right of Space on the categorized symbol panel for one-thumb reach, and polished its margins and key styling.
- One-handed mode now supports dragging the side handle to resize keyboard width live, and scales key and candidate font sizes down proportionally with the narrower width.
- Lowered the minimum keyboard height to 60% in both Input options and live on-keyboard height resizing.
- Added progressive speed- and distance-based acceleration to "Swipe left on Delete to select", while keeping single-character precision when sliding back right.
- Shuangpin hints now display on any custom layout covering all 26 letters, and built-in separator, Shift, and Delete keys can be tapped, moved, or removed directly in the Keyboard layouts editor.
- Unified broken-keystroke typo repair with language-model sentence scoring (including `t`/`y` slips) and kept language-model reranking active after Backspace.
- Typing with Songyan Pinyin is faster, especially in long sentences; corrections for neighboring-key typos are more accurate, and picking a corrected word no longer saves the mistyped spelling to your user dictionary.
- Raised the maximum "Bottom gap" limit in Input options to 96 dp.
- Glide typing is no longer limited to 26-key layouts (now works on 14-, 18-key, custom letter layouts, and the 26-key English page of 9-key; 9-key Chinese stays tap-only), shows live candidates while sliding with more forgiving path tolerance, and feeds strokes atomically to avoid candidate stutter with the on-device language model.
- Tapping "Keyboard height" in Quick Settings now lets you drag directly on the real keyboard to resize it live in place.
- Glide typing no longer auto-commits; consecutive strokes stay in composition and Backspace undoes one stroke at a time.
- Replaced the 3 fixed keyboard height presets in Input options with a continuous 80%–125% control and a live draggable preview; changes in Quick Settings also apply immediately.
- Built-in pages in Page Library can now be edited directly with one-tap Restore Defaults, and the number-pad editor now shows a live full-page preview.
- Completed English words ended by Enter or punctuation, as well as English words committed with Enter in Chinese mode, are now remembered locally.
- Removed the fuzzy pinyin options from Songyan Pinyin settings.
- "Bottom gap" in Input options now defaults to "Auto": automatically adds comfortable clearance on full-screen gesture devices without a system IME bar, with an explicit Auto toggle inside the dialog, while staying compact on standard navigation bars and landscape.
- Refined Settings UX: moved tablet and foldable layout options into a dedicated "Large screens & split" sub-page, hid one-hand width while off, grouped "Vibrate on release" under Key feedback, showed current status on "Shuangpin hints", added a live themed keyboard preview to Keyboard appearance, scrolled and highlighted search targets (with Back exiting search first), auto-focused the Try out field, and streamlined Songyan Pinyin import to pre-select only primary 26-key pinyin while dismissing the banner on "Start using".
- Polished keyboard and panel visuals: boosted active half contrast on the language switch key, labeled Space "English" in English mode, surfaced "." and "/" beside Space in URL fields, removed redundant 1–0 corner hints and clipboard/emoji buttons in password fields, and refined the one-hand restore icon, Quick Insert rail spacing, and clipboard empty-state action button.
- Completed words typed in English mode and English candidates explicitly selected in Chinese mode are now remembered locally and prioritized in completions and glide typing, while password and no-personalized-learning fields never learn.
- Significantly accelerated on-device language model CPU inference through multi-threading and vector optimizations without increasing memory usage.
- Improved on-device language model responsiveness during fast typing and held Backspace, and tuned Songyan Pinyin's mixed-English default weight so everyday English words and abbreviations rank higher during Chinese input.
- "Side margins on large screens" now applies globally across the entire keyboard frame (candidate bar, toolbar, clipboard panel, emoji & symbol panel, tool panel, and keyboard switcher menu), not only the key grid.
- Upgraded on-device language model (`.sylm`) accuracy and typing speed across Light, Balanced, and Aggressive tiers with KV-cached surgical span patching, zero-hijack broken-keystroke typo repair (broken syllables, double-taps, transpositions, and omissions), faster commit-time KV-cache reuse, and leaner per-keystroke candidate reranking.
- Retired the Typo correction toggle and stopped applying adjacent-key correction so accurate inputs are never hijacked and typing latency drops; also removed the generic "Corrections and suggestions" entry from Input options and hid duplicate schema switches while Songyan Pinyin is active.
- Significantly reduced local storage usage and save wait times by deduplicating compiled dictionaries across versions, referencing `.sygr` grammar models directly without duplicating them on each save, and reclaiming deleted input scheme trash sooner.
- Streamlined My Keyboards and Add Keyboard UX: My Keyboards now displays a clean unified list of added keyboards without empty input-method sections or repeated "Add keyboard" buttons, paired with a single multi-select dialog grouped by input method.
- Improved grammar model (`.sygr`) sentence scoring and language model (`.sylm`) inference speed and sentence reranking, using synchronous confidence-gated generation on Balanced and Aggressive tiers so top candidates never jump after appearing.
- When Songyan Pinyin is in use, the home screen and Settings search now include a direct "Songyan Pinyin settings" entry, and the Songyan Pinyin settings screen adds a top-bar Save button.

### Fixed

- Fixed Rime Wanxiang not working on the 9-key keyboard. With dictionaries that include tones, the 9-key left column and the 14-key and 18-key reading row now list each pinyin once, covering the words of every tone.
- Fixed the keyboard possibly keeping the old grammar model after updating an input scheme that has one.
- Fixed Input Schemes showing a keyboard that cannot be used as the one in use. It is now marked as unavailable and can be removed.
- Fixed Songyan Pinyin 2-syllable words having single characters pushed ahead of full-word homophones on page 1, everyday 3–4 letter pinyin initial abbreviations (such as `yyds`, `xswl`, `sjh`) being miscorrected, and pure-pinyin inputs being polluted by English completions.
- Fixed the candidate bar flickering during fast continuous typing, and improved mixed-English input (including common abbreviations and minor typos) alongside 26-key and 9-key typo correction accuracy.
- Fixed manually imported language models not activating sentence reranking when the performance tier in Songyan Pinyin settings was set to Off.
- Fixed the 9-key symbol key's corner `0` only responding to long-press and ignoring vertical flick gestures.
- Fixed updating the Songyan Pinyin hotwords dictionary in Dictionaries always failing with a signature check error on Android 13 and newer devices.
- Fixed the highlighted first-candidate capsule failing to fit extra-large candidate fonts or narrow cell padding in the candidate bar.
- Fixed custom folded layouts (such as duplicated/edited 14-key or merged 9-key layouts) getting stuck on "Preparing…" with built-in input schemes, prevented keycap labels and corner/Shuangpin hints from crowding at 60% keyboard height, and updated "Paste appearance JSON" to unwrap fenced JSON snippets and preserve the text on import failure.
- Fixed 9-key layouts occasionally swallowing candidates or dropping characters after selecting a syllable or during continuous typing.
- Fixed duplicated or custom multi-code layouts (such as a 14-key copy) getting stuck on "Preparing…" in My Keyboards.
- Fixed 9-, 14-, and 18-key layouts typing raw digits or failing to compose after an app update or input scheme reload.
- Fixed the keyboard switcher menu and My Keyboards listing all input methods of another input scheme even when only specific ones had keyboards added.
- Fixed glide typing occasionally dropping the next glide during fast input, a letter tapped after an English glide joining the previous word, long glides being recognized poorly, and taps that slid slightly being treated as glides; Full Pinyin glides now accept lue and nue, and the first glide no longer stalls.
- Fixed English memory losing recently learned words after the keyboard reloads, no longer saving once it holds many words, and remembering misrecognized glided words.
- Fixed hotwords updates possibly damaging the dictionary or switching to the built-in input scheme when storage is full or the new dictionary cannot be used.
- Fixed expanded multi-row candidates on large screens stopping before filling the bottom visible row (making it look like no more candidates exist), pressing Back during live keyboard height resize dismissing the whole keyboard, Quick Settings "Keyboard height" not showing the exact percentage, and edge-case conflicts between hotwords sync and stacked custom dictionaries.
- Fixed unexpected candidates when retyping the same spelling right after deleting committed text or moving the cursor.
- Fixed sent messages briefly lingering in the text field after tapping Send in chat apps such as Telegram.
- Fixed toggling light/dark theme resetting English input mode, typing consecutive capitals accidentally triggering Caps Lock, and tapping Settings on the empty-keyboard banner not opening Add Input Scheme directly.
- Fixed English-mode dictionary suggestions failing to appear in chat/search fields, after switching editors, or losing the first letter in editors with unknown initial selection (password and no-personalized-learning fields still hide suggestions and never learn).
- Fixed exact English words occasionally being miscorrected into Chinese during mixed input, multi-syllable typo repair misses, and editors that hide text before the cursor clearing language model context.
- Fixed post-commit next-word predictions occasionally showing garbled replacement glyphs after uncommon or Cantonese characters.
- Fixed mid-word wrapping and uneven button heights in the Simplified & Traditional, punctuation, and quote-style selectors on Songyan Pinyin settings under longer localized labels such as English.
- Fixed image quick-paste chips not appearing after copying an image in apps that do not declare rich-media MIME types (such as WeChat, Notes, or browsers) or when the clipboard uses `image/*`, `text/uri-list`, or hybrid HTML+image clips.
- Aligned Songyan Pinyin's mixed-English default weight (`1.1`) so English words surface cleanly alongside Songyan Pinyin v1.0.1 even with typo correction enabled.
- Fixed an issue where pressing a hardware key and passing through a non-editor window could leave subsequent Chinese editors stuck in ASCII/English mode.
- Rolling-release downloads such as Songyan Pinyin now switch immediately from "Downloading…" to "Importing…" once the archive finishes downloading.
- Input schemes whose dictionaries live in subdirectories (such as Songyan Pinyin's `dicts/`) are now properly detected as Chinese input methods.
- The in-keyboard switcher and layout pages no longer mislabel Songyan Pinyin's Xiaohe input method as the built-in Xiaohe Shuangpin.

- My Keyboards now lists 14-, 18- and 9-key keyboards for input schemes not in use, showing "Preparing…" until they are ready, instead of only 26 keys.
- Add a keyboard again offers the standard 26-key layout for input schemes such as 万象拼音, not only a 26-key layout with extra digit and symbol keys.
- Input schemes downloaded from Enable Songyan or the home page now also say when they need a grammar model and offer to download it, not only on the Input schemes page; models already imported are no longer asked for again.
- Custom text boxes such as Douyin live-room comments are no longer stuck in English; the language switch key now switches them to Chinese.
- Enabling only a language model (`.sylm`) now generates multiple sentence candidates for reranking during continuous typing instead of bypassing it.
- Holding an arrow key or Delete in the edit panel now repeats that key instead of firing its neighbour, and moving the cursor clears stale predictions so the toolbar returns.

## 0.2.0 (2026-11-20)

### 新增

- 支持蓝牙等实体键盘：按键交给正在使用的输入方案，打字时显示候选栏；选词、翻页、标点、切换到英文和方案选单（F4）都按输入方案自己的设置。
- 「输入选项」新增「左滑删除键选择文字」（默认关闭）：按住删除键向左滑选中文字，松手删除。
- 「我的键盘」：每个输入方案可以加入多个键盘布局，长按语言切换键在键盘菜单里切换；装好输入方案后可以直接选要用的键盘。
- 键盘菜单里可以切换输入方案自带的开关。
- 「字体」：导入字体，分别设置候选栏和按键的字体。
- 候选栏可以关闭「显示注释」。
- 输入方案页单独列出依赖包，并写明哪个输入方案在用它。
- 可以像桌面版 Rime 一样导入 Rime 文件夹。
- 新的应用图标，与 iOS 版一致。

### 改进

- 「添加键盘」只列出当前输入方案用得上的布局；缺少必需的键时写明缺哪个键。
- 每个输入方案的 Rime 配置分开保存。
- 键盘布局编辑器的预览与实际键盘一致。
- 脚本出错时显示说明文字，不再显示原始报错。
- 「添加键盘」也列出已经添加的键盘，显示为灰色，标明「已添加」。
- 语言切换键按输入方案的语言显示：韩文显示「한/A」，认不出语言的显示「文/A」，不再一律显示「中/英」。
- 设置里的说明改称「语言切换键」，不再用「中/英」称呼这个键。
- 9 键键盘空格右边的键改为「符」，与 iOS 一致：点按打开符号，长按输入 0。

### 修复

- 刚打开松烟时，首页短暂误报「下载输入方式」「输入方案尚未就绪」。
- 部署出错的输入方案会被反复重试。
- 发布版读不出脚本的名称和说明。

### New

- Bluetooth and other hardware keyboards type through the input scheme in use, with the candidate bar showing while you type; picking candidates, paging, punctuation, switching to English and the scheme menu (F4) follow the input scheme's own settings.
- "Swipe left on Delete to select" in Input Options (off by default): hold Delete and slide left to select text, lift to delete it.
- My Keyboards: add several keyboard layouts to each input scheme and switch between them from the keyboard menu (press and hold the language switch key); after installing an input scheme you can pick the keyboards to use right away.
- The keyboard menu can switch the options an input scheme provides.
- Fonts: import fonts and choose one for the candidate bar and one for the keys.
- "Show notes" can be turned off for the candidate bar.
- Input Schemes lists dependency packages separately and says which input scheme uses each one.
- Import a Rime folder as you would on desktop Rime.
- A new app icon, the same as on iOS.

### Improved

- "Add keyboard" lists only layouts the current input scheme can use, and names any key it needs that a layout lacks.
- Each input scheme keeps its own Rime configuration.
- The keyboard layout editor previews exactly what the keyboard shows.
- Script errors are explained in words instead of raw error text.
- "Add keyboard" also lists the keyboards already added, greyed out and marked "Added".
- The language switch key follows the input scheme's language: 한/A for Korean and 文/A when the language is unknown, instead of always 中/英.
- Settings call it the language switch key instead of naming it by its 中/英 face.
- On the 9-key keyboard, the key right of the space bar is now 符, as on iOS: tap it for symbols, press and hold it to type 0.

### Fixed

- Right after opening Songyan, the home page briefly said "Download an input method" and "Input schemes are not ready yet."
- An input scheme whose setup failed was retried over and over.
- Release builds could not read a script's name and description.
