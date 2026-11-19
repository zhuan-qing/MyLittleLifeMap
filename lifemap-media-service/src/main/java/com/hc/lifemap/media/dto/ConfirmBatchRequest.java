package com.hc.lifemap.media.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 把批次里的几张照片绑定到一条刚建好的记录（V2-B / T16）。
 *
 * <p>一次只绑一组：前端是"逐组建记录、逐组绑定"，绑完一组用户就能看到那条记录，
 * 不必等整批结束。批次是否全部确认，由服务端在绑完后按剩余张数判定。</p>
 *
 * <p>{@code photoIds} 必须非空：空列表是一次没有意义的调用，直接拒掉比静默成功好
 * ——静默成功会让前端以为绑上了，实际全在批次里。</p>
 */
public record ConfirmBatchRequest(
        @NotNull Long placeId,
        @NotEmpty List<Long> photoIds) {
}
