package com.example.carwithin

/** 625X 输出画面在 640×480 帧里的摆放方式。 */
enum class FillMode(val label: String, val scale: StreamProfile.Scale) {
    /** 保持比例，16:9 内容上下留黑边（默认，不裁切不变形）。 */
    FIT("等比 · 黑边", StreamProfile.Scale.FIT),

    /** 保持比例放大到填满，左右被裁掉（适合想看清中间内容）。 */
    CROP("裁切填满", StreamProfile.Scale.CROP),

    /** 直接拉满 640×480，内容会变形（字会变胖）。 */
    STRETCH("拉伸填满", StreamProfile.Scale.STRETCH),
}
