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
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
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

    /** EXIF 的墙钟时间格式：{@code 2026:10:11 18:14:47}。 */
    private static final DateTimeFormatter WALL_CLOCK = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss");

    /** 提示里只显示时分——日期在别的字段里已经有了。 */
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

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

            // 交叉校验：视频截图这类"工具生成的图"会把 UTC 值塞进 DateTimeOriginal，
            // 而 IFD0 DateTime 存的是真实本地时间（实测 vivo 的 Videoshot：
            // DateTimeOriginal 10:14、IFD0 18:14，差正好一个时区）。两个字段打架时
            // 单看一个必然错一边，所以这里比对墙钟差。
            String conflict = null;
            if (offsetTag == null) {
                LocalDateTime originalWall = wallTime(sub, ExifDirectoryBase.TAG_DATETIME_ORIGINAL);
                LocalDateTime fileWall = wallTime(ifd0, ExifDirectoryBase.TAG_DATETIME);
                if (originalWall != null && fileWall != null) {
                    long diffMinutes = Duration.between(originalWall, fileWall).toMinutes();
                    long absMinutes = Math.abs(diffMinutes);
                    int offsetHours = (int) (zone.getOffset(System.currentTimeMillis()) / 3_600_000L);

                    if (looksLikeZoneShift(absMinutes, offsetHours)) {
                        // 采用 IFD0 的墙钟：在这类图里它才是真实本地时间
                        taken = Date.from(fileWall.atZone(zone.toZoneId()).toInstant());
                        conflict = "照片的两个时间字段相差 " + (absMinutes / 60) + " 小时，"
                                + "已采用 " + fileWall.format(HH_MM) + "（文件时间），不对请手动改";
                    } else if (absMinutes >= 2) {
                        // 不是整时区差，可能是编辑后另存：保持拍摄时间，但要说出来
                        conflict = "两个时间字段不一致（" + originalWall.format(HH_MM)
                                + " 与 " + fileWall.format(HH_MM) + "），已采用拍摄时间";
                    }
                }
            }

            ExifMeta exif = new ExifMeta(
                    orientation == null ? ExifMeta.NORMAL : orientation,
                    taken == null ? null : OffsetDateTime.ofInstant(taken.toInstant(), zone.toZoneId()),
                    intOrNull(sub, ExifDirectoryBase.TAG_EXIF_IMAGE_WIDTH),
                    intOrNull(sub, ExifDirectoryBase.TAG_EXIF_IMAGE_HEIGHT));

            GeoLocation location = gps == null ? null : gps.getGeoLocation();
            // 6 位小数对齐 NUMERIC(10,6)；不在读取层截成 5 位，否则精度损失无法复原
            Double lng = location == null ? null : round6(location.getLongitude());
            Double lat = location == null ? null : round6(location.getLatitude());

            return new PhotoMeta(exif, lng, lat, hintOf(taken, offsetTag, zone, conflict));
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
    private String hintOf(Date taken, String offsetTag, TimeZone zone, String conflict) {
        // 字段打架的说明比"按本机推定"更有信息量，优先展示
        if (conflict != null) {
            return conflict;
        }
        if (taken == null || offsetTag != null) {
            return null;
        }
        return "原片未写时区，按本机 " + offsetText(zone) + " 推定";
    }

    /**
     * 两个时间字段的差是否"像是时区错位"。
     *
     * <p>判定条件写死成"差正好等于本机时区偏移、或它的两倍"：一个是漏加时区，
     * 两个是加了两次（工具链最典型的两种错法）。**不**用"差是 8 的倍数"这种宽口径——
     * 那会把"两小时前用修图软件另存过"也判进来。</p>
     *
     * <p>本机在 UTC（偏移 0）时直接返回 false：这种情况下 8 小时的差不可能来自时区换算。</p>
     */
    static boolean looksLikeZoneShift(long absMinutes, int localOffsetHours) {
        if (localOffsetHours == 0) {
            return false;
        }
        long shift = Math.abs((long) localOffsetHours) * 60L;
        return absMinutes == shift || absMinutes == shift * 2;
    }

    /** EXIF 的墙钟时间：{@code 2026:10:11 18:14:47}。 */
    private LocalDateTime wallTime(Directory directory, int tag) {
        String raw = stringOrNull(directory, tag);
        if (raw == null) {
            return null;
        }
        try {
            return LocalDateTime.parse(raw, WALL_CLOCK);
        } catch (DateTimeParseException e) {
            return null;
        }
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
