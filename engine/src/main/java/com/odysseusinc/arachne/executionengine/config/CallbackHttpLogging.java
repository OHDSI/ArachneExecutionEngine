package com.odysseusinc.arachne.executionengine.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.function.Supplier;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.springframework.stereotype.Component;

/** Spring and Apache HTTP diagnostics can include the credential-bearing request target and response body. */
@Component
public final class CallbackHttpLogging extends TurboFilter {
    private static final ScopedValue<Boolean> IN_CALLBACK_EXCHANGE = ScopedValue.newInstance();

    @PostConstruct
    void install() {
        var context = (LoggerContext) LoggerFactory.getILoggerFactory();
        setContext(context);
        start();
        context.getTurboFilterList().addFirst(this);
    }

    @PreDestroy
    void uninstall() {
        ((LoggerContext) getContext()).getTurboFilterList().remove(this);
        stop();
    }

    public static <T> T withoutTransportLogs(Supplier<T> exchange) {
        return ScopedValue.where(IN_CALLBACK_EXCHANGE, true).call(exchange::get);
    }

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] args, Throwable error) {
        return IN_CALLBACK_EXCHANGE.isBound() ? FilterReply.DENY : FilterReply.NEUTRAL;
    }
}
