package com.stravastats.app;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
            ClientRegistrationRepository clientRegistrationRepository) throws Exception {

        OAuth2AuthorizationRequestResolver resolver =
                new StravaAuthorizationRequestResolver(clientRegistrationRepository,
                        "/oauth2/authorization");

        // Handler que hace compatible Thymeleaf _csrf.token con CookieCsrfTokenRepository
        CsrfTokenRequestAttributeHandler requestHandler = new CsrfTokenRequestAttributeHandler();
        // Evita el doble-encoding XOR que rompe los formularios Thymeleaf
        requestHandler.setCsrfRequestAttributeName(null);

        http
            .csrf(csrf -> csrf
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(requestHandler)
            )
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/", "/error").permitAll()
                .anyRequest().authenticated()
            )
            .oauth2Login(oauth2 -> oauth2
                .authorizationEndpoint(endpoint -> endpoint
                    .authorizationRequestResolver(resolver)
                )
            )
            .logout(logout -> logout
                .logoutUrl("/logout")
                .logoutSuccessUrl("/")
                .invalidateHttpSession(true)
                .clearAuthentication(true)
                .deleteCookies("JSESSIONID")
            );

        return http.build();
    }

    /**
     * Resolver personalizado para Strava:
     * 1. Elimina PKCE
     * 2. Fuerza el scope como un único string separado por comas en la URL
     *    (Strava rechaza scope codificado como espacio o múltiples parámetros)
     * 3. Sobreescribe la authorizationRequestUri con la URL corregida
     */
    static class StravaAuthorizationRequestResolver implements OAuth2AuthorizationRequestResolver {

        private final DefaultOAuth2AuthorizationRequestResolver delegate;

        StravaAuthorizationRequestResolver(ClientRegistrationRepository repo, String baseUri) {
            this.delegate = new DefaultOAuth2AuthorizationRequestResolver(repo, baseUri);
        }

        @Override
        public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
            OAuth2AuthorizationRequest req = delegate.resolve(request);
            return customize(req);
        }

        @Override
        public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String clientRegistrationId) {
            OAuth2AuthorizationRequest req = delegate.resolve(request, clientRegistrationId);
            return customize(req);
        }

        private OAuth2AuthorizationRequest customize(OAuth2AuthorizationRequest req) {
            if (req == null) return null;

            // Unir scopes en un único string separado por comas (Strava lo requiere así)
            Set<String> scopes = req.getScopes();
            String scopeStr = String.join(",", scopes);

            // Construir additionalParams sin PKCE y con scope como string único
            Map<String, Object> additionalParams = new LinkedHashMap<>(req.getAdditionalParameters());
            additionalParams.remove("code_challenge");
            additionalParams.remove("code_challenge_method");

            // Reconstruir la URI de autorización reemplazando el parámetro scope
            String originalUri = req.getAuthorizationRequestUri();
            String fixedUri = UriComponentsBuilder.fromUriString(originalUri)
                    .replaceQueryParam("scope", scopeStr)
                    .replaceQueryParam("code_challenge")
                    .replaceQueryParam("code_challenge_method")
                    .build(true)   // ya codificada
                    .toUriString();

            return OAuth2AuthorizationRequest.from(req)
                    .scopes(scopes)
                    .additionalParameters(additionalParams)
                    .authorizationRequestUri(fixedUri)
                    .attributes(attrs -> {
                        attrs.remove("code_challenge");
                        attrs.remove("code_challenge_method");
                        attrs.remove("code_verifier");
                    })
                    .build();
        }
    }
}
