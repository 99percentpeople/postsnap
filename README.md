# PostSnap

原生 Android 明信片收藏应用。界面为英文，支持 Android 8.0 及以上的 ARM64 设备。设计说明见 [DESIGN.md](DESIGN.md)，[交互稿](design/postsnap.html) 可以在浏览器里独立预览。

## 使用

- 在 Postcards 页面点 Scan，首次允许相机权限。取景时保持卡片四角可见，点框内录入单张，移动手机即可继续。左下角切换补光，右下角缩略图返回卡库。
- 竖屏手机上取景画面按屏幕宽度等比显示，镜头保持 1×，上下留出的空间用于操作。横版和竖版卡可以同框，裁切和卡库网格保留每张卡的比例。点画面空白处对焦和测光，约三秒后恢复连续对焦。保留自动曝光。设备支持时，卡片稳定且自动白平衡收敛后暂时锁定色彩。移开卡片、切换补光、重新对焦或亮度持续明显变化时重新测量。取景画面上下滑动不会改变曝光或白平衡。
- 取景时只有图案细节一致、识别文字相符或视觉证据充分的卡片才会提示库中候选。点开核对后，可查看原卡或另存一张。证据不足或多个候选难以区分时按新卡处理。
- 点框后先浮出选中区域的预览。确认高清裁片并保存后，向任意方向滑动裁片即可翻面，点空白背面锁定正面并补扫。多张同框时先核对两面，再点 Pair sides。只收正面时可继续扫下一张，等约 4 秒自动收起，或长按选择 Dismiss preview。正面已保存在应用内，取消补扫也会保留。
- 在详情页点卡片或向任意方向滑动即可 3D 翻面。上下滑动和斜滑都有效，拖动不足时会回弹。在卡片外上下滑动可滚动页面。背面为空时，点空白背面即可补扫。长按卡库或详情页的卡片，Show front 和 Show back 可以直接查看指定面，Swap front and back 会永久对调两面。再次对调可以复原。
- 长按卡库或详情页里的卡片，底部菜单选 Retake front 或 Retake back。背面已录入时才显示重拍背面的选项。扫描后短暂显示的裁片也能长按重拍正面。点选取景框，对比 Current 与 New，点 Replace front 或 Replace back 才会替换。Try again 可重选，Cancel 保留原图。替换后该面重新离线识别，保留手动校对、另一面、标题、标签和联系人。可在 Review 中点 Restore recognized text 查看新识别的原文。
- 长按卡库、详情页或刚扫描的裁片，点 Delete postcard。核对缩略图后点 Delete 会永久移除整张卡及其正背面、识别和校对文字、标签关联与本卡联系人。Cancel 保留卡片。扫描中的 Dismiss preview 仅收起裁片。
- 在详情页点 Add contact 或已有联系人。每张卡有一个姓名和 Phone、Email、Website、Address、WeChat、Other 六栏，每栏都能存多条。点栏目名称可多选正反面离线识别的内容，Suggested 优先列出匹配的值，Card text 可选其他文字。点栏旁的 + 手填。每行右侧箭头可以移除、移到其他栏或设为姓名。点 Save 保存本卡联系人。无需大语言模型或系统通讯录权限。
- 在详情页校对文字、设置自定义标签。列表顶部标签可横向滑动，选多个标签时取交集。右上角菜单切换 Grid view 和 List view。默认双列瀑布流，每张卡片含文字和标签的高度上限为 320 dp，竖图等比缩小完整显示。

## 构建

使用 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。通过 Android Studio 打开根目录，或设置 ANDROID_HOME 后使用 Gradle Wrapper。工程设置及模块构建脚本使用 Kotlin DSL。

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

首次构建需要下载依赖。安装后的应用不申请网络、系统相册或通讯录权限。图片和索引保存在应用私有的 noBackupFilesDir，卸载或清除数据会丢失收藏。当前版本没有导出功能。

当前树莓派工作区的 Linux ARM64 工具链在用户目录中。可用以下命令复现本机构建，常规 Android Studio 构建无需传入该选项。

```sh
JAVA_HOME="$HOME/.cache/postsnap/jdk" ./gradlew \
  -Pandroid.aapt2FromMavenOverride="$HOME/.cache/postsnap/aapt2" \
  assembleDebug testDebugUnitTest assembleDebugAndroidTest
```

## 验证

```sh
./gradlew :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant app.postsnap android.permission.CAMERA
adb shell am instrument -w app.postsnap.test/androidx.test.runner.AndroidJUnitRunner
```

DeviceTest 使用生成的印刷样本检查四边形检测、裁切、离线 OCR、旧版升级、联系方式及两面重拍后的数据持久化。FlowTest 需要解锁且可用的后置摄像头，检查预览、手势、底部菜单、重拍确认和联系人字段选择。相机测试只观察帧与控制状态，落盘测试使用单独的样本目录。

## 实现范围

- CameraX 预览、分析和点选取图使用独立分辨率，共用视口。分析流请求 1280 × 720，OpenCV 在长边最多 1024 像素的副本上查找轮廓和直线。短时断边时用光流和图像特征核对位置。点选后通过 ImageCapture 在内存请求 3840 × 2160 图像，重新匹配四角、位置和画面特征，再从高清图校正和裁切。具体分辨率由设备协商。设备无法同时绑定三个用例时，从分析帧裁切。透视校正按矩形的四角、焦距和传感器尺寸估算拍摄前的长宽比。角点不可靠或相机信息不足时采用几何估计。旧裁片保持不变。
- 颜色特征仅用于初筛。新旧卡都可从现有缩略图提取局部明暗分布，与现场卡面进行旋转对齐，再依据可用的离线 OCR 文字和联系方式排除冲突。点击后按实际裁片复核。反光、模糊、低对比度、相同图案及 OCR 误读仍可能造成误判或漏报。
- 取景提示使用轻量预读。保存后在本机按面运行五个随包的文字模型，覆盖拉丁字母、中文、日文、韩文及天城文，按行合并候选。手写识别和混排准确率需要实物验证。进程被终止后，未处理的面会在下次打开卡库时继续。
- SQLite 保存卡片、正背面、识别原文、校对内容、标签和联系人。联系人按卡片保存，可复用其他卡片的联系方式。搜索在本地卡片集合中匹配，尚未为大规模收藏建立全文索引。卡库按每一面的实际长宽比预留空间，并缓存近期缩略图。旧版卡片首次打开时在后台读取图片尺寸，无需重新扫描。
