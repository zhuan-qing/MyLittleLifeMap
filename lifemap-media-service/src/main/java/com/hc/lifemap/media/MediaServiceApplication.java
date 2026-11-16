package com.hc.lifemap.media;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 媒体服务：照片上传、EXIF 方向纠正、WebP 与缩略图生成、对象存储读写、孤儿照片对账。
 *
 * <p>{@code @EnableScheduling} 是为 P6-T03 的每日对账加的（{@code job/PhotoReconcileJob}）；
 * {@code @EnableFeignClients} 是因为对账要问 place 拿待处理事件——事件表在 place_db，
 * 按数据归属只能走内部接口（见 {@code client/PlaceEventClient}）。</p>
 */
@ConfigurationPropertiesScan
@EnableDiscoveryClient
@EnableFeignClients
@EnableScheduling
@SpringBootApplication
public class MediaServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(MediaServiceApplication.class, args);
    }
}
