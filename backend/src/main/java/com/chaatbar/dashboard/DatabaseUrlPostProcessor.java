package com.chaatbar.dashboard;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Managed hosts (Render, Neon, Heroku) hand out a single DATABASE_URL like postgres://user:pass@host:5432/db?sslmode=require.
 * JDBC needs the pieces separately, so this converts it before the DataSource is created.
 */
public class DatabaseUrlPostProcessor implements EnvironmentPostProcessor {
    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication app) {
        String raw = env.getProperty("DATABASE_URL");
        if (raw == null || raw.isBlank()) return;
        try {
            URI uri = new URI(raw.replaceFirst("^postgres(ql)?://", "http://"));
            Map<String, Object> p = new HashMap<>();
            int port = uri.getPort() > 0 ? uri.getPort() : 5432;
            String query = uri.getRawQuery();
            // external hosts need TLS; Render's internal hostnames (no dots) do not
            if ((query == null || !query.contains("sslmode")) && uri.getHost() != null && uri.getHost().contains(".")) query = (query == null ? "" : query + "&") + "sslmode=require";
            p.put("spring.datasource.url", "jdbc:postgresql://" + uri.getHost() + ":" + port + uri.getPath() + (query == null ? "" : "?" + query));
            if (uri.getRawUserInfo() != null) {
                String[] ui = uri.getRawUserInfo().split(":", 2);
                p.put("spring.datasource.username", URLDecoder.decode(ui[0], StandardCharsets.UTF_8));
                if (ui.length > 1) p.put("spring.datasource.password", URLDecoder.decode(ui[1], StandardCharsets.UTF_8));
            }
            env.getPropertySources().addFirst(new MapPropertySource("databaseUrl", p));
        } catch (Exception e) {
            throw new IllegalStateException("DATABASE_URL is not a valid PostgreSQL URL");   // never echo the value: it holds a password
        }
    }
}
