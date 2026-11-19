package com.hc.lifemap.media.storage;

import com.hc.lifemap.media.config.S3Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Error;

import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 对象存储门面：存 / 取预签名地址 / 删 / 查存在 / 列举，五件事。
 *
 * <p>桶是私有的，前端拿到的地址必须由后端签出来，不能自己拼 {@code endpoint + key}。
 * SDK 异常统一包成 {@link StorageException}，调用方不必认识 {@code S3Exception} 那一套。</p>
 */
@Component
public class S3Storage {

    private static final Logger log = LoggerFactory.getLogger(S3Storage.class);

    /** S3 单次批量删除上限：协议与 SDK 都卡在 1000。 */
    private static final int DELETE_BATCH = 1000;

    private final S3Client client;
    private final S3Presigner presigner;
    private final S3Properties properties;

    public S3Storage(S3Client client, S3Presigner presigner, S3Properties properties) {
        this.client = client;
        this.presigner = presigner;
        this.properties = properties;
    }

    /**
     * 写入对象，返回原 key（调用方要拿它落库）。
     *
     * @param size 从 {@code stream} 能读到的字节数，必须准确——S3 的签名会校验长度
     */
    public String put(String key, InputStream stream, long size, String contentType) {
        try {
            client.putObject(PutObjectRequest.builder()
                    .bucket(properties.bucket())
                    .key(key)
                    .contentType(contentType)
                    .build(), RequestBody.fromInputStream(stream, size));
            return key;
        } catch (Exception e) {
            throw new StorageException("写入对象失败: " + key, e);
        }
    }

    /** 带签名的临时 GET 地址，有效期取 {@code lifemap.storage.s3.presign-ttl}。 */
    public String presignedGet(String key) {
        try {
            return presigner.presignGetObject(GetObjectPresignRequest.builder()
                            .signatureDuration(properties.presignTtl())
                            .getObjectRequest(GetObjectRequest.builder()
                                    .bucket(properties.bucket())
                                    .key(key)
                                    .build())
                            .build())
                    .url()
                    .toString();
        } catch (Exception e) {
            throw new StorageException("生成预签名地址失败: " + key, e);
        }
    }

    /**
     * 流式读对象，调用方负责关闭。导出打包时要的正是这个——不能把几十 MB 原图先读进堆再写出去。
     *
     * <p>对象不存在时抛 {@link StorageException}（内部接口据此回错误，不做静默兜底）。</p>
     */
    public InputStream get(String key) {
        try {
            return client.getObject(GetObjectRequest.builder()
                    .bucket(properties.bucket())
                    .key(key)
                    .build());
        } catch (Exception e) {
            throw new StorageException("读取对象失败: " + key, e);
        }
    }

    /** 删除对象；对象本来就不存在时 S3 返回 204，天然幂等。 */
    public void remove(String key) {
        try {
            client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(properties.bucket())
                    .key(key)
                    .build());
        } catch (Exception e) {
            throw new StorageException("删除对象失败: " + key, e);
        }
    }

    /**
     * 批量删除，返回**失败**的 key（成功的不会出现在结果里）。
     *
     * <p>为什么要有它：撤销一个 200 张的批次是 600 个对象，逐个 {@code deleteObject}
     * 就是 600 次往返——本地 RustFS 也要几秒，真上了云会直接超时。</p>
     *
     * <p>整批请求失败时把这一批 key 原样返回，而不是抛异常：调用方已经软删了记录，
     * 对象删不掉只能留给对账任务收尾（与 {@code PhotoCommandService} 同一口径）。
     * 抛出去会让"照片记录已删、对象没删"这个可恢复状态变成一个 500。</p>
     */
    public List<String> removeAll(Collection<String> keys) {
        List<String> failed = new ArrayList<>();
        List<String> chunk = new ArrayList<>(DELETE_BATCH);

        for (String key : keys) {
            if (key == null || key.isBlank()) {
                continue;
            }
            chunk.add(key);
            if (chunk.size() >= DELETE_BATCH) {
                failed.addAll(deleteChunk(chunk));
                chunk.clear();
            }
        }
        if (!chunk.isEmpty()) {
            failed.addAll(deleteChunk(chunk));
        }
        return failed;
    }

    private List<String> deleteChunk(List<String> keys) {
        try {
            DeleteObjectsResponse response = client.deleteObjects(DeleteObjectsRequest.builder()
                    .bucket(properties.bucket())
                    .delete(Delete.builder()
                            .objects(keys.stream()
                                    .map(key -> ObjectIdentifier.builder().key(key).build())
                                    .toList())
                            // quiet 只回失败项：成功的那几百条没必要传回来
                            .quiet(true)
                            .build())
                    .build());
            return response.errors().stream().map(S3Error::key).toList();
        } catch (Exception e) {
            log.warn("批量删除失败，{} 个对象留给对账: {}", keys.size(), e.toString());
            return new ArrayList<>(keys);
        }
    }

    /**
     * 对象是否存在。只有「对象不存在」返回 false——桶不存在、凭据错、网络不通都是真故障，
     * 一律抛出去，别让配置错误伪装成"文件没传上来"。
     */
    public boolean exists(String key) {
        try {
            client.headObject(HeadObjectRequest.builder()
                    .bucket(properties.bucket())
                    .key(key)
                    .build());
            return true;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return false;
            }
            throw new StorageException("查询对象失败: " + key, e);
        } catch (Exception e) {
            throw new StorageException("查询对象失败: " + key, e);
        }
    }

    /**
     * 按前缀列出对象（P6-T03 的孤儿扫描用）：只回 key、最后修改时间、字节数，不回内容。
     *
     * <p>用 paginator 而不是自己处理 continuation token：S3 的 ListObjectsV2 一次最多 1000 个，
     * 照片攒到几百张就有上千个对象，手写翻页很容易漏掉最后一页。</p>
     *
     * <p>只给元数据不给流，是为了让"列一遍桶"这件事稳在几 MB 内存里——真正占空间的是图片字节，
     * 扫描阶段根本不需要读它们。</p>
     *
     * @param prefix 必须以 {@code /} 结尾，否则 {@code originals} 会把 {@code originals-bak/...}
     *               一起列进来（前缀匹配是按字符串算的）
     */
    public List<StoredObject> list(String prefix) {
        try {
            List<StoredObject> objects = new ArrayList<>();
            client.listObjectsV2Paginator(ListObjectsV2Request.builder()
                            .bucket(properties.bucket())
                            .prefix(prefix)
                            .build())
                    .contents()
                    .forEach(object -> objects.add(
                            new StoredObject(object.key(), object.lastModified(), object.size())));
            return objects;
        } catch (Exception e) {
            throw new StorageException("列举对象失败: " + prefix, e);
        }
    }

    /**
     * 桶里一个对象的元数据。
     *
     * @param lastModified 服务端写入时间；对账靠它判断"是否已过 7 天宽限期"，缺了就当新对象不删
     */
    public record StoredObject(String key, Instant lastModified, Long size) {
    }

    /** 对象存储读写失败；上传链路（P2-T02）据此映射成 20501 对象存储读写失败。 */
    public static class StorageException extends RuntimeException {

        public StorageException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
