package com.yovo.lib_common.network.api;

/**
 * 可注入的重试休眠策略（便于单元测试消除真实等待）。
 */
public interface NetworkSleeper {

    void sleep(long millis) throws InterruptedException;
}
