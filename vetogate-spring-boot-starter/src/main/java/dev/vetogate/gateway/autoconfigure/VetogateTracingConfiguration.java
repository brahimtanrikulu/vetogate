package dev.vetogate.gateway.autoconfigure;

import dev.vetogate.gateway.observability.MicrometerTraceHeaders;
import dev.vetogate.gateway.observability.TraceHeaders;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Passes trace context headers on to HTTP upstreams when Micrometer Tracing is on the classpath.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "io.micrometer.tracing.propagation.Propagator")
class VetogateTracingConfiguration {

    @Bean
    @ConditionalOnMissingBean(TraceHeaders.class)
    TraceHeaders vetogateTraceHeaders(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        return new MicrometerTraceHeaders(tracer, propagator);
    }
}
