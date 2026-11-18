package com.hc.lifemap.media.image;

import com.drew.imaging.ImageMetadataReader;
import com.drew.lang.GeoLocation;
import com.drew.metadata.Directory;
import com.drew.metadata.Metadata;
import com.drew.metadata.MetadataException;
import com.drew.metadata.exif.ExifDirectoryBase;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.ExifSubIFDDirectory;
import com.drew.metadata.exif.GpsDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.TimeZone;

/**
 * 从图片字节里读 EXIF：方向（1–8）、拍摄时间、EXIF 记录的宽高、GPS 坐标。
 *
 * <p>只读不写——{@code metadata-extractor} 本身也不支持写回，而这个项目的原则是原图永不修改，
 * 方向只在生成派生图时应用一次（P2-T04）。</p>
 *
 * <p><b>两个入口，一份实现：</b>{@link #read(byte[])} 给派生图链路（只要方向与时间），
 * {@link #readPhotoMeta(byte[])} 给照片导入（还要 GPS）。前者委托给后者，所以解析逻辑只有
 * 一份——两份 {@code ImageMetadataReader} 调用迟早会在某个字段上出现分歧。</p>
 *
 * <p>任何读取失败都退化成 {@link PhotoMeta#none()}：EXIF 属于"锦上添花"的元数据，
 * 缺了最多是照片方向不对或要手填位置，不该让整次上传失败。</p>
 */
@Component
public class ExifReader {

    private static final Logger log = LoggerFactory.getLogger(ExifReader.class);

    /** 派生图链路用：只关心方向、时间、宽高。 */
    public ExifMeta read(byte[] imageBytes) {
        return readPhotoMeta(imageBytes).exif();
    }

    /** 照片导入用：在 {@link ExifMeta} 之上再加 WGS-84 坐标与一句来源说明。 */
    public PhotoMeta readPhotoMeta(byte[] imageBytes) {
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(imageBytes));
            ExifIFD0Directory ifd0 = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
            ExifSubIFDDirectory sub = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
            GpsDirectory gps = metadata.getFirstDirectoryOfType(GpsDirectory.class);

            Integer orientation = intOrNull(ifd0, ExifDirectoryBase.TAG_ORIENTATION);

            // DateTimeOriginal 不带时区，是"墙钟时间"。优先用 EXIF 自己记的时区偏移
            // （EXIF 2.31 的 OffsetTimeOriginal，metadata-extractor 里叫 TAG_TIME_ZONE_ORIGINAL）；
            // 没写才退回本机时区。无参的 getDateOriginal() 会把它当 UTC，
            // 拍于 14:30 的照片会变成 22:30。
            String offsetTag = stringOrNull(sub, ExifDirectoryBase.TAG_TIME_ZONE_ORIGINAL);
            TimeZone zone = zoneOf(offsetTag);
            Date taken = sub == null ? null : sub.getDateOriginal(zone);

            ExifMeta exif = new ExifMeta(
                    orientation == null ? ExifMeta.NORMAL : orientation,
                    taken == null ? null : OffsetDateTime.ofInstant(taken.toInstant(), zone.toZoneId()),
                    intOrNull(sub, ExifDirectoryBase.TAG_EXIF_IMAGE_WIDTH),
                    intOrNull(sub, ExifDirectoryBase.TAG_EXIF_IMAGE_HEIGHT));

            GeoLocation location = gps == null ? null : gps.getGeoLocation();
            // 6 位小数对齐 NUMERIC(10,6)；不在读取层截成 5 位，否则精度损失无法复原
            Double lng = location == null ? null : round6(location.getLongitude());
            Double lat = location == null ? null : round6(location.getLatitude());

            return new PhotoMeta(exif, lng, lat, hintOf(taken, offsetTag, zone));
        } catch (Exception e) {
            // 不是图片、容器损坏、字段类型不对，都走这里
            log.debug("EXIF 读取失败，按无 EXIF 处理: {}", e.toString());
            return PhotoMeta.none();
        }
    }

    /**
     * 只有"时间可能是猜的"才给提示：原片写了时区偏移就是确定的，不必解释。
     * 这句会原样显示在确认界面上，所以要说得像人话。
     */
    private String hintOf(Date taken, String offsetTag, TimeZone zone) {
        if (taken == null || offsetTag != null) {
            return null;
        }
        return "原片未写时区，按本机 " + offsetText(zone) + " 推定";
    }

    /** EXIF 写的形如 {@code +08:00}；脏值（空、乱码、缺冒号）一律退回本机时区。 */
    private TimeZone zoneOf(String offsetTag) {
        if (offsetTag == null) {
            return TimeZone.getDefault();
        }
        try {
            return TimeZone.getTimeZone(ZoneOffset.of(offsetTag));
        } catch (RuntimeException e) {
            log.debug("EXIF 时区偏移无法解析，按本机时区处理: {}", offsetTag);
            return TimeZone.getDefault();
        }
    }

    private String offsetText(TimeZone zone) {
        int minutes = zone.getOffset(System.currentTimeMillis()) / 60_000;
        int abs = Math.abs(minutes);
        return String.format("%s%02d:%02d", minutes < 0 ? "-" : "+", abs / 60, abs % 60);
    }

    private Integer intOrNull(Directory directory, int tag) {
        if (directory == null || !directory.containsTag(tag)) {
            return null;
        }
        try {
            return directory.getInt(tag);
        } catch (MetadataException e) {
            return null;
        }
    }

    private String stringOrNull(Directory directory, int tag) {
        if (directory == null || !directory.containsTag(tag)) {
            return null;
        }
        // getString 不抛受检异常：字段类型不对时返回 null 或原始 toString
        String value = directory.getString(tag);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Double round6(double value) {
        return Math.round(value * 1_000_000d) / 1_000_000d;
    }
}
