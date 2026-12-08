# 更新日志 · Changelog

## 未发布

### 新增

- 推荐列表首位新增「松烟拼音」，并附带专属「松烟拼音设置」：支持切换端侧智能模型档位、上屏联想预测、粤语词库、简繁输出、中英混输、表情与标点等选项。
- 使用松烟拼音时，「输入选项」新增「滑行输入」（默认关闭），可在 26 键上连滑字母输入全拼、双拼（小鹤 / 自然码 / 微软）或英文。
- 设置首页「内容」下新增「词库」页，整合「松烟拼音热词库」与「自定义词库」，支持手动更新、停用以及可选的后台自动同步。
- 设置首页与搜索新增「语法与语言模型」页，支持导入、切换与删除本地模型，并可单独开关「上屏联想预测」。
- 剪贴板快捷粘贴新增支持图片、动图和视频；「常用语与剪贴板」支持自定义历史条目上限（10–200 条）。
- 「键盘布局」支持在 14 键、18 键和 9 键上自定义每个按键的编码组合。

### 改进

- 「输入选项」的键盘高度改为 80%–125% 连续调节，支持实时拖动预览，快捷设置中调整也会立即生效。
- 「页面库」可以直接编辑内置页面并一键恢复默认，编辑数字九宫格时新增整页实时预览。
- 英文模式下输入的单词（包括按回车或标点结束）以及中文模式下选中的英文词会本地记忆，在补全和滑行输入中优先出现。
- 「输入选项」中的「底部留白」默认改为「自动」，全面屏手势设备上自动留出舒适高度。
- 重构「我的键盘」与「添加键盘」，改为统一列表展示并支持一次多选添加多个布局。
- 提升端侧语言模型的整句纠错准确率与推理速度，同时降低输入方案和模型的本地存储占用。
- 移除了「错键纠正」和松烟拼音里的模糊音开关；整理了「输入选项」「大屏与拆分」和「键盘外观」的设置结构，并在键盘外观顶部加入实时配色预览。
- 优化键盘视觉细节：大屏两侧留白现作用于整个键盘区域，英文模式空格键显示「English」，网址输入框空格旁提供「.」和「/」。

### 修复

- 修复删除已上屏文字或移动光标后，重新输入相同读音时候选异常的问题。
- 修复在 Telegram 等聊天软件中点按发送后，文字在输入框短暂滞留的问题。
- 修复在微信、笔记、浏览器等应用中复制图片后，工具栏不显示快捷粘贴胶囊的问题。
- 修复英文模式下在聊天框、搜索框或切换输入框后缺少英文补全的问题。
- 修复中文输入完整英文单词时被误纠错为汉字，以及上屏联想在生僻字后偶现乱码方块的问题。
- 修复切换深浅色模式重置英文状态、连续输入大写误触大写锁定，以及实体键盘切回中文输入框停留在英文模式的问题。
- 修复部分输入方案语言切换键显示异常、万象拼音缺少标准 26 键、以及抖音直播间评论框无法切换到中文的问题。
- 修复编辑面板长按方向键或删除键误触相邻按键的问题。

### New

- Added Songyan Pinyin at the top of the recommended list, along with a dedicated "Songyan Pinyin settings" screen for smart model tiers, next-word prediction, Cantonese lexicon, Simplified/Traditional output, mixed English, emoji, and punctuation.
- Added "Glide typing" in Input options (off by default, available with Songyan Pinyin) to swipe across 26-key layouts for full pinyin, double pinyin (Xiaohe / Ziranma / Microsoft), or English.
- Added a "Dictionaries" page under Content in Settings combining Songyan Pinyin hotwords and custom dictionaries, with manual updates, a disable toggle, and optional background auto-sync.
- Added a top-level "Grammar and language models" page in Settings and search to import, switch, and delete local models, with an independent toggle for next-word prediction.
- Added rich media support (images, GIFs, and videos) to clipboard quick-paste chips, and a customizable clipboard history limit (10–200 items) in Phrases and clipboard.
- Added custom key code grouping for 14-, 18-, and 9-key layouts in Keyboard layouts.

### Improved

- Replaced the 3 fixed keyboard height presets in Input options with a continuous 80%–125% control and a live draggable preview; changes in Quick Settings also apply immediately.
- Built-in pages in Page Library can now be edited directly with one-tap Restore Defaults, and the number-pad editor now shows a live full-page preview.
- Completed English words (including words ended by Enter or punctuation) and English words chosen in Chinese mode are now remembered locally for completions and glide typing.
- "Bottom gap" in Input options now defaults to Auto on full-screen gesture devices.
- Streamlined My Keyboards and Add Keyboard into a single flat list with multi-select layout adding.
- Improved on-device language model accuracy and typing speed, and reduced local storage used by input schemes and models.
- Removed the Typo correction toggle and Songyan Pinyin fuzzy pinyin options; reorganized Input options, Large screens & split, and added a live palette preview to Keyboard appearance.
- Refined keyboard layout details: large-screen side margins now apply to the full keyboard area, Space shows "English" in English mode, and URL fields place "." and "/" beside Space.

### Fixed

- Fixed unexpected candidates when retyping the same spelling right after deleting committed text or moving the cursor.
- Fixed sent messages briefly lingering in the text field after tapping Send in chat apps such as Telegram.
- Fixed image quick-paste chips not appearing after copying images in apps such as WeChat, Notes, or browsers.
- Fixed missing English completions in chat and search fields or after switching text fields.
- Fixed full English words being miscorrected into Chinese during mixed input, and garbled prediction glyphs after uncommon characters.
- Fixed theme switches resetting English mode, consecutive capitals triggering Caps Lock, and hardware keyboard navigation leaving Chinese fields stuck in English.
- Fixed language switch key labels for some schemes, missing standard 26-key layout for schemes such as 万象拼音, and Douyin live-room comment boxes staying locked in English.
- Fixed holding an arrow key or Delete in the edit panel triggering adjacent keys.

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
