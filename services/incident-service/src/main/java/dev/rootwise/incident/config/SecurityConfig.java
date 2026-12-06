package dev.rootwise.incident.config;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

/**
 * Roles:
 *  VIEWER    read incidents
 *  RESPONDER read + approve/reject remediation + record deployments
 *  SERVICE   ai-service: read deployment history only (it can never approve or execute)
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        http
                // Session cookie is SameSite=Strict and the API only accepts JSON bodies; see docs/adr/006.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/health", "/actuator/prometheus").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/alerts/**").permitAll() // bearer token checked in controller
                        .requestMatchers(HttpMethod.POST, "/api/incidents/*/proposals/*/approve",
                                "/api/incidents/*/proposals/*/reject").hasRole("RESPONDER")
                        .requestMatchers(HttpMethod.POST, "/api/deployments").hasRole("RESPONDER")
                        .requestMatchers(HttpMethod.POST, "/api/reports/digest").hasRole("RESPONDER")
                        .requestMatchers(HttpMethod.GET, "/api/deployments", "/api/deployments/**")
                                .hasAnyRole("VIEWER", "RESPONDER", "SERVICE")
                        .requestMatchers("/api/**").hasAnyRole("VIEWER", "RESPONDER")
                        .anyRequest().denyAll())
                .httpBasic(Customizer.withDefaults())
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)));
        return http.build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    UserDetailsService users(RootwiseProperties props, PasswordEncoder encoder) {
        var u = props.users();
        return new InMemoryUserDetailsManager(
                User.withUsername("viewer").password(encoder.encode(u.viewerPassword())).roles("VIEWER").build(),
                User.withUsername("responder").password(encoder.encode(u.responderPassword())).roles("RESPONDER").build(),
                User.withUsername("ai-service").password(encoder.encode(u.aiServicePassword())).roles("SERVICE").build());
    }

    @Bean
    AuthenticationManager authenticationManager(UserDetailsService users, PasswordEncoder encoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(users);
        provider.setPasswordEncoder(encoder);
        return new ProviderManager(provider);
    }
}
