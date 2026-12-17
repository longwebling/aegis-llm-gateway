package com.aegis.gateway.admin.service;

import reactor.core.publisher.Mono;

/**
 * 管理端配置变更热刷新通知器：
 * 当通过 gateway-admin 新增/吊销 Key、修改通道权重或路由规则后，立刻通知 gateway-core 刷新内存路由与鉴权快照。
 */
@FunctionalInterface
public interface ConfigChangeNotifier {

    Mono<Void> reloadFromDatabase();
}
