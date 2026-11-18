package com.hc.lifemap.media.image;

/**
 * 一张照片"能被业务用上"的全部元数据：EXIF 与 GPS 坐标。
 *
 * <p>为什么不把这些字段直接塞进 {@link ExifMeta}：{@code ExifMeta} 的语义是"生成派生图
 * 所需要的信息"（方向、拍摄时间、宽高），{@code ImagePipeline} 只认这几样。GPS 与派生图
 * 无关，混进去会让上传链路拿到一堆用不到的东西，也会让既有构造点跟着改。</p>
 *
 * <p><b>坐标一律是 WGS-84 原值</b>，与 EXIF 存的完全一致。GCJ-02 的换算只发生在
 * place-service 的 {@code resolveCoordinates}——媒体服务碰坐标系转换，迟早会出现
 * "同一张照片在两个服务里算出两个位置"。</p>
 *
 * @param exif   方向、拍摄时间、EXIF 里的宽高；读不到时为 {@link ExifMeta#none()}
 * @param lngWgs WGS-84 经度，保留 6 位小数（对齐 {@code NUMERIC(10,6)}）；没有 GPS 时为 null
 * @param latWgs WGS-84 纬度，同上
 * @param hint   给用户看的一句话说明，只在"值可能是猜的"时给出（如时区缺失）；正常为 null
 */
public record PhotoMeta(ExifMeta exif, Double lngWgs, Double latWgs, String hint) {

    /** 没有元数据 / 读不出来时的兜底：全空，不抛异常。 */
    public static PhotoMeta none() {
        return new PhotoMeta(ExifMeta.none(), null, null, null);
    }

    /** 经纬度必须成对出现才算有坐标——只读到一半的情况按"没有"处理。 */
    public boolean hasGps() {
        return lngWgs != null && latWgs != null;
    }

    public boolean hasTakenAt() {
        return exif != null && exif.takenAt() != null;
    }
}
