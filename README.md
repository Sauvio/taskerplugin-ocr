An OCR tasker plugin that can recognize texts on image. 

This App is based on <a href="https://developers.google.com/ml-kit/vision/text-recognition/v2/android">ML Kit text-recognition v2</a>


## 🚀<font color="#2467d6"><b>Features</b></font>

* A Tasker plugin [TaskerPlugin](https://github.com/joaomgcd/TaskerPluginSample/blob/master/README.md).
* Recognizes tall screenshots at their native scale by reading overlapping tiles, and runs the Chinese
  and the Latin recognizer together, keeping the better reading of each line. Both can be turned off in
  Settings.
* `%coordinates` reports one box per text region the result can locate on its own - a word or a date
  rather than a whole line or paragraph - so items that merely share a baseline (「12.30 12.31」,
  「第1次 - 第2次 - 第3次」) each keep their own boundingBox. The full block/line/element/symbol
  hierarchy with confidences stays in `%text`.
* The preview and the image saved by the plugin outline those same regions, so the picture shows the
  selection a Tasker task actually receives instead of one box around a whole row.
## 📲<font color="#2467d6"><b>设置说明</b></font>
Tasker Plugin OCR 设置页中各选项的含义、默认值、适用场景，以及“自适应阈值”子页的配置项。  
当前 App 仅包含 `res/values`，没有中文语言包，因此界面显示为英文；下表提供中英文对照与中文解释。

数据来源：`ocr_preference.xml`、`ocr_preference_adaptive_threshold.xml`、`strings.xml`、`bools.xml`、`arrays.xml`、`BitmapUtils.kt`。

---

### 一、主设置页

主设置页共 9 项。

| 界面英文 | 中文名 | 默认     | 说明                                       | 建议 |
|---|---|-------:|------------------------------------------|---|
| Tile Image | 分块识别 |    ✅ 开 | 长图切成若干横向重叠小块，分别识别后再拼回去。长截图里的小字更清楚，代价是更慢。 | 保持开启。识别特别慢、或图片本身不高时可关闭。 |
| Also Use Latin Model | 同时使用英文（拉丁）模型 |    ✅ 开 | 中文模型 + 英文模型各识别一遍，逐行挑选更好的那个结果。            | 保持开启。只有英文的截图也一样；中文模型读英文字母较差。 |
| Grayscale | 转灰度（去颜色） |    ❌ 关 | 把彩色图变成黑白灰，是很多增强处理的前提。                    | 想开启下面的“增强对比度”“OTSU”时，必须先开启它。 |
| Enhance Contrast | 增强对比度 |    ❌ 关 | 把偏灰、发暗的文字拉得更黑更清楚（局部自适应）。必须先开启“转灰度”。      | 截图发灰、文字和背景差不多深时使用。 |
| Un-Sharp Masking | 锐化（强化边缘） |    ❌ 关 | 让模糊文字的笔画边缘更硬一点。                          | 照片拍得有点糊时尝试。 |
| OTSU Threshold | OTSU 二值化（黑白分离） |    ❌ 关 | 自动寻找阈值，把图变成纯黑字白底。必须先开启“转灰度”。             | 背景复杂、光照不均的拍照图。 |
| Deskew Image | 摆正（去倾斜） |    ❌ 关 | 检测整页文字倾斜角度并转正。                           | 用手拍的书本/屏幕，文字是斜的时使用。 |
| Adaptive Threshold | 自适应阈值 |    ❌ 关 | 再走一遍 OpenCV 的局部阈值处理，把图变成黑白；打开后下面会多出一个子设置页。 | 上面几项都不够用时再试，详见子项。 |
| Save data | 保存带框的图 |    ❌ 关 | 把画了识别框和文字的图存成 JPEG 文件（画质压到 30）。          | 想核对“到底框在哪、认成了什么”时开启。 |

---

### 二、Adaptive Threshold Configuration 子页

只有开启主设置页的 **Adaptive Threshold** 后，才会出现该子页。

| 界面英文 | 中文 | 默认 | 说明 |
|---|---|---:|---|
| Adaptive threshold max value | 阈值输出最大值 | 200.0 | 二值化后白字/白底的亮度。填 `0` 会被拒绝，并提示 `Assign a non-zero value`。 |
| Adaptive threshold method | 阈值算法 | `MEAN_C`（均值） | 可选 `MEAN_C` / `GAUSSIAN_C`。高斯加权在噪点多时更稳。 |
| Adaptive threshold type | 输出类型 | `BINARY` | `BINARY` = 白底黑字；`BINARY_INV` = 反色，适合深色背景/白字。 |
| Adaptive threshold block size | 邻域块大小 | 25 | 每个像素参考多大范围来计算局部阈值。必须是大于 1 的奇数；填 `24` / `0` 会被拒绝。 |
| Adaptive threshold mean | 均值偏移量 | 10.0 | 在局部均值上再加减这个量，用来决定“算字还是算底”。调大 → 字变少；调小/负数 → 噪声变多。 |

---

### 三、关键注意事项

- **Grayscale 是前置条件**：开启 `Enhance Contrast` 或 `OTSU Threshold` 前，必须先开启 `Grayscale`。
- **Adaptive Threshold 会展开子设置页**：主开关关闭时，子页不出现。
- **Adaptive threshold max value 不能为 0**：填 `0` 会被拒绝并弹出提示。
- **Adaptive threshold block size 必须是大于 1 的奇数**：例如 `24`、`0` 都会被拒绝。
- **输出类型选择**：普通白底黑字用 `BINARY`；深色背景/白字用 `BINARY_INV`。
- **均值偏移量影响识别倾向**：调大更容易减少文字，调小或设为负数更容易引入噪声。
- **Save data 会生成 JPEG**：用于核对识别框和识别结果，画质压缩到 30。