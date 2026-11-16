package com.hc.lifemap.place;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * 地点服务：地点 CRUD、时间轴、导出、高德 POI 与逆地理代理、WGS-84 → GCJ-02 坐标转换。
 *
 * <p>{@code @EnableFeignClients} 是为 B1 加的：列表要带照片张数与封面，而照片在 media_db，
 * 按数据归属只能走 {@code media-service} 的内部接口问它要（见 {@code client/MediaPhotoClient}）。</p>
 */
@ConfigurationPropertiesScan
@EnableDiscoveryClient
@EnableFeignClients
@SpringBootApplication
public class PlaceServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(PlaceServiceApplication.class, args);
    }
}
