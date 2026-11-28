package io.paideia.enrollment.service.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.service.registry.ImportHttpServices;

import io.paideia.enrollment.service.client.CourseClient;
import io.paideia.enrollment.service.client.PaymentClient;

@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "courses", types = CourseClient.class)
@ImportHttpServices(group = "payments", types = PaymentClient.class)
public class RestClientConfig {

    @Bean
    RestClientHttpServiceGroupConfigurer httpServiceConfigurer() {

        return groups -> {

            groups.filterByName("courses").forEachClient((group, builder) -> builder.requestInterceptor((request, body, execution) -> {
                if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {

                    var incomingRequest = attributes.getRequest();
                    String simulation = incomingRequest.getHeader("X-Course-Simulation");

                    if (simulation != null) {
                        String[] steps = simulation.split(",", -1);
                        Integer savedIndex = (Integer) incomingRequest.getAttribute("courses.simulation.index");
                        int index = savedIndex == null ? 0 : savedIndex;
                        String currentSimulation = steps[Math.min(index, steps.length - 1)].trim();
                        incomingRequest.setAttribute("courses.simulation.index", index + 1);
                        request.getHeaders().set("X-Course-Simulation", currentSimulation);
                    }
                }
                return execution.execute(request, body);
            }));
            groups.filterByName("payments").forEachClient((group, builder) -> builder.requestInterceptor((request, body, execution) -> {
                var authentication = SecurityContextHolder.getContext().getAuthentication();

                if (authentication instanceof JwtAuthenticationToken jwt) {
                    request.getHeaders().setBearerAuth(jwt.getToken().getTokenValue());
                }

                return execution.execute(request, body);
            }));
        };
    }
}
