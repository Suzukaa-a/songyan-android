# 更新日志 · Changelog

## 未发布

### 新增

- 「松烟拼音」：支持全拼、双拼（小鹤、自然码、微软）和粤拼，在「添加输入方案」里点按即可下载。
- 「松烟拼音设置」：调整智能模型、上屏联想预测、简繁、表情和标点，也可以打开「粤语词库」。
- 「语音输入」支持离线听写。打开「离线识别」下载模型（约 694 MB），再按住工具栏的麦克风说话；松开结束，上滑保持听写，下滑取消。
- 听写后可以直接上屏，也可以「先校对」：容易听错的词会高亮，点按就能改选。
- 「中英文之间加空格」（默认关闭）：听写时在英文两侧各加一个空格。
- 「句末标点」：听写结果的句末标点可以选「关」「仅长句」或「开」，默认「仅长句」。
- 「键盘布局」里，按键和长按选项可以设为「语音输入」。
- 9 键、14 键和 18 键支持中英混输。
- 「滑行输入」（默认关闭）：使用松烟拼音时，在字母键上连滑拼写全拼、双拼或英文。
- 「上屏后提示撤销」（默认关闭）：撤回刚上屏的词，重新选字。
- 「上滑删除键清空输入」（默认关闭）：清空还没上屏的内容。
- 「词库」页：管理松烟拼音热词库和自定义词库。
- 「语法与语言模型」页：导入、选择和删除模型。
- 「键盘外观」可以直接在应用内编辑，也可以复制和粘贴外观 JSON。
- 「键盘布局」可以设置 14 键、18 键和 9 键哪些编码合用一个键。
- 「页面库」可以编辑内置页面，也可以恢复默认。
- 复制图片、动图或视频后，工具栏会显示快捷粘贴。
- 剪贴板历史可以设置保留条数。
- 英文模式会记住你打过的单词，拼错时给出建议。
- 悬浮键盘：在「键盘设置」里打开，可以拖动位置和调整宽度。

### 改进

- 连续打字时，按下字母键就会显示，不用等松手。
- 键盘高度可以在 50%–150% 之间连续调节，也可以直接在键盘上拖动。
- 「键盘布局」的「长按选项」可以选择和点按相同的动作，也可以设为「移动光标」；空格键加了其他选项后，仍能长按移动光标。
- 离线听写时轻点麦克风，会提示「长按说话，或上滑保持听写」；还没允许使用麦克风时，在键盘上就能允许。
- 单手模式可以拖动侧边空白调整宽度。
- 可以用 TalkBack 调整键盘高度和单手模式宽度。
- 可以用 TalkBack 滚动表情、符号和常用语面板。
- 「底部留白」默认自动调整，上限提高到 96 dp。
- 「左滑删除键选择文字」滑得越快，选得越多。
- 「添加键盘」可以一次添加多个键盘。
- 「大屏两侧留白」现在作用于整个键盘。
- 自定义布局只要有完整的 26 个字母，就能显示双拼提示。
- 9 键左侧的常用标点增加到四个。
- 密码框不再显示剪贴板和表情按钮。
- 大文件下载中断后会接着下载。
- 输入方案和语法模型占用的存储空间更少。
- 搜索设置后会直接跳到对应的选项。
- 自定义词库统一放在「词库」页，「Rime 配置」改为单独的页面，都可以从「输入方案」页进入。
- 搜索设置时可以找到「松烟拼音设置」里的选项。
- 语言或语法模型无法加载时，在「松烟拼音设置」里提示并提供重新下载、重新导入或重试。
- 在「键盘布局」恢复内置布局、在「Rime 配置」恢复原样前，会先确认。
- 导入符号库会替换现有内容时，会先确认。
- 移除「在网页上编辑外观」。
- 剪贴板记录的删除按钮单独分开，删除后 5 秒内可以撤销。
- 下载语音模型时离开松烟，不会再中断。
- 下载由多个文件组成的输入方案更快。
- 下载、导入或更新输入方案后，准备得更快。
- 更新应用后，输入方案还没准备好时，可以先输入英文。
- 不再支持输入方案自带的联想词库（predict.db）；这类方案仍可导入和打字，只是上屏后不再联想。

### 修复

- 关闭振动后，面板、键盘菜单和长按候选词仍会振动。
- 更新应用或输入方案后，9 键、14 键或 18 键可能直接输出数字。
- 使用自定义布局时，键盘可能一直停在「正在准备…」。
- 使用 TalkBack 时，刚打开的表情、符号和常用语面板可能读不出内容。
- 剪贴板里有长文字时，打开「常用语与剪贴板」会卡顿。
- 刚打开「常用语与剪贴板」时，会闪一下「还没有常用语」。
- 在面板里按住分类或按钮时，上面的文字会消失。
- 使用 TalkBack 时，手指滑过候选词和工具栏按钮后抬起，会误触。
- 万象拼音不能使用 9 键，「添加键盘」里也没有标准 26 键。
- 更新带语法模型的输入方案后，键盘可能继续使用旧模型。
- 「输入方案」可能把用不了的键盘显示为正在使用。
- 九键选定读音后可能少字，或找不到下一个音节。
- 快速打字时候选栏频繁闪动。
- 用松烟拼音打长句时，拼音之间的空格时有时无。
- 用松烟拼音时，第一个字只打声母（如「hyongdeya」），首选会漏掉这个字。
- 连续退格后点选候选词，可能选中另一个词。
- 连续更改输入方案或「Rime 配置」时，后一次更改可能失败，要重试才能生效。
- 改完键盘布局马上添加键盘，新键盘可能一直用不了。
- 切换输入框后，候选词可能受上一个输入框影响。
- 展开多行候选时，后面的候选可能不再加载。
- 忘记一个词后再选一次，会恢复以前的选词偏好。
- 在聊天应用里点按发送后，文字会在输入框里短暂停留。
- 抖音直播间的评论框只能输入英文。
- 用过实体键盘后，中文输入框可能停在英文模式。
- 切换深浅色后，英文模式会被重置。
- 连续输入大写字母会误触大写锁定。
- 9 键「符」键角上的 0 不能滑动输入。
- 在编辑面板长按方向键或删除键，可能误触旁边的按键。
- 部分中文输入方案的语言切换键没有显示「中/英」。
- 符号、短语和剪贴板面板没有内容时，提示文字和按钮可能重叠。
- 没有最近使用的符号时，符号面板会停在空的「最近」。
- 使用手势导航时，键盘第一次弹出，最下面一排按键可能被手势条盖住。
- 键盘第一次弹出时，高度会突然变化。
- 刚打开「常用语与剪贴板」就删除或修改常用语、剪贴板记录，列表可能又显示旧内容。
- 给空格键、语言切换键和切换输入法键添加的「长按选项」不生效。
- 旋转屏幕或切换深浅色后，外观编辑器里未保存的修改会丢失。
- 粘贴、从链接导入或编辑脚本出错时，对话框会直接关闭并丢失已输入的内容。

### New

- Songyan Pinyin, with full pinyin, double pinyin (Xiaohe, Ziranma and Microsoft) and Jyutping. Download it from Add input scheme.
- Songyan Pinyin settings: adjust the smart model, next-word prediction, script, emoji and punctuation, or turn on the Cantonese lexicon.
- Offline dictation in Voice input. Turn on Offline recognition to download the model (about 694 MB), then hold the toolbar microphone to speak. Release to finish, slide up to keep recording, or slide down to cancel.
- Insert dictation immediately or review it first. Uncertain words are highlighted; tap one to pick another.
- Space around English (off by default): put a space on each side of English words in Chinese dictation.
- Closing punctuation: keep it off, for long sentences only (the default), or on in dictation.
- In Keyboard layouts, a key or a long-press choice can be Voice input.
- Type Chinese and English together on 9-key, 14-key and 18-key layouts.
- Glide typing (off by default): with Songyan Pinyin, slide across the letters to type full pinyin, double pinyin or English.
- Post-commit undo (off by default): take back the word you just inserted and choose again.
- Swipe up on Delete to clear input (off by default): discard what you have not inserted yet.
- Dictionaries page for Songyan Pinyin hotwords and your own dictionaries.
- Grammar & Language Models page to import, choose and delete models.
- Edit the keyboard appearance in the app, or copy and paste it as JSON.
- Keyboard layouts let you choose which codes share a key on 14-, 18- and 9-key layouts.
- Edit the built-in pages in Page library, or restore the originals.
- Paste a copied image, GIF or video from the toolbar.
- Set how many clipboard items to keep.
- English mode remembers the words you type and suggests corrections.
- Floating keyboard: turn it on in Keyboard settings, then move it and change its width.

### Improved

- While you type a word, letters appear as soon as you press the key, not when you lift your finger.
- Set the keyboard height anywhere from 50% to 150%, or drag it on the keyboard itself.
- In Keyboard layouts, Long-press choices offer the same actions as a tap, plus Move the cursor. The space bar still moves the cursor when held after you add other choices.
- Tapping the microphone for offline dictation shows “Hold to speak, or slide up to lock”, and you can allow the microphone right from the keyboard.
- Drag the empty side area to resize the one-handed keyboard.
- Adjust the keyboard height and one-handed width with TalkBack.
- Scroll the emoji, symbol and phrase panels with TalkBack.
- Bottom gap adjusts automatically by default and can go up to 96 dp.
- Swipe left on Delete to select picks up more text the faster you swipe.
- Add several keyboards at once in Add keyboard.
- Large-screen side margins now apply to the whole keyboard.
- Any custom layout with all 26 letters can show double pinyin hints.
- The 9-key side column now shows four common punctuation marks.
- Password fields no longer show the clipboard and emoji buttons.
- Interrupted downloads of large files pick up where they stopped.
- Input schemes and grammar models take up less storage.
- Settings search jumps straight to the option you choose.
- Settings search finds the options in Songyan Pinyin settings.
- Songyan Pinyin settings warn when a language or grammar model fails to load, with a direct action to download again, import again, or retry.
- Keyboard layouts and Rime configuration ask before restoring the originals.
- Importing a symbol library asks before replacing the current one.
- Removed the web appearance editor.
- Custom dictionaries are now all on the Dictionaries page, and “Rime configuration” has its own page. Both open from Input Schemes.
- Each clipboard item now has a separate Delete button, with five seconds to undo.
- Leaving Songyan while the voice model downloads no longer interrupts it.
- Input schemes made of several files download faster.
- Input schemes get ready faster after a download, an import or an update.
- After an app update, you can type English until the input scheme is ready.
- Prediction databases that come with a scheme (predict.db) are no longer supported. Such schemes still import and type, without predictions after a commit.

### Fixed

- Panels, the keyboard menu and held candidates still vibrated with Vibration turned off.
- 9-, 14- and 18-key keyboards could type digits after an app or input scheme update.
- Custom layouts could leave the keyboard stuck on "Preparing…".
- With TalkBack, the emoji, symbol and phrase panels could be unreadable right after opening.
- Opening Phrases and clipboard lagged when the clipboard held long text.
- Opening Phrases and clipboard briefly said there were no phrases.
- Holding a tab or button in a panel hid its label.
- With TalkBack, lifting your finger from a candidate or toolbar button activated it.
- Wanxiang Pinyin could not use the 9-key layout, and its standard 26-key layout was missing from Add keyboard.
- The keyboard could keep using an old grammar model after its input scheme was updated.
- Input schemes could show an unusable keyboard as the one in use.
- Choosing a reading on the 9-key keyboard could drop characters or hide the next syllable.
- The candidate bar flickered during fast typing.
- The spaces between syllables came and went while typing long sentences with Songyan Pinyin.
- With Songyan Pinyin, the first suggestion could drop the first word when only its initial was typed, as in "hyongdeya".
- Tapping a suggestion after several backspaces could insert a different word.
- Changing the input scheme or Rime configuration twice in a row could make the second change fail until you tried again.
- A keyboard added right after editing a layout could stay unusable.
- Suggestions could be affected by the text field you just left.
- Expanded suggestions could stop loading.
- Choosing a forgotten word again restored its old ranking.
- Sent text stayed in the input field for a moment in chat apps.
- Douyin live comments only accepted English.
- Chinese text fields could stay in English mode after using a hardware keyboard.
- Switching between light and dark mode reset English mode.
- Typing capitals quickly could turn on Caps Lock.
- The 0 in the corner of the 9-key 符 key could not be typed by swiping.
- Holding an arrow or Delete in the editing panel could press a neighbouring key.
- The language switch key did not show 中/英 for some Chinese input schemes.
- The message and button in an empty symbol, phrase or clipboard panel could overlap.
- The symbol panel opened on an empty Recent tab when there were no recent symbols.
- With gesture navigation, the bottom row could sit under the gesture bar the first time the keyboard opened.
- The keyboard changed height just after it first opened.
- Deleting or editing a phrase or clipboard item right after opening Phrases and clipboard could bring the old list back.
- Long-press choices added to the space bar, the language key or the keyboard switch key did nothing.
- Rotating the screen or switching between light and dark mode lost unsaved edits in the appearance editor.
- A failed paste, link import or script edit closed the dialog and lost what you typed.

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
