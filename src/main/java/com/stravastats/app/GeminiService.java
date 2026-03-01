package com.stravastats.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import jakarta.annotation.PostConstruct;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

@Service
public class GeminiService {

    private static final Logger log = LoggerFactory.getLogger(GeminiService.class);

    private static final String GEMINI_URL =
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=";

    private record CacheEntry(String result, Instant createdAt) {}
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private static final long CACHE_MINUTES = 30;

    private final Map<String, ReentrantLock> userLocks = new ConcurrentHashMap<>();

    @Value("${gemini.apikey}")
    private String apiKey;

    private final RestTemplate rest = new RestTemplate();
    private final ObjectMapper om = new ObjectMapper();
    private final UserProfileRepository profileRepo;

    public GeminiService(UserProfileRepository profileRepo) {
        this.profileRepo = profileRepo;
    }

    @PostConstruct
    public void init() {
        log.info(">>> Gemini API key cargada: {}", apiKey);
        cache.clear();
    }

    /**
     * Analiza el perfil deportivo del atleta usando los datos de Strava.
     */
    public String analyzeAthlete(String athleteId,
                                  String athleteName,
                                  JsonNode recentActivities,
                                  JsonNode stats,
                                  List<Map<String, Object>> sportBreakdown) {

        CacheEntry cached = cache.get(athleteId);
        if (cached != null &&
            Instant.now().isBefore(cached.createdAt().plusSeconds(CACHE_MINUTES * 60))) {
            log.info("Respuesta Gemini desde caché para atleta: {}", athleteId);
            return cached.result();
        }

        ReentrantLock lock = userLocks.computeIfAbsent(athleteId, k -> new ReentrantLock());
        lock.lock();
        try {
            cached = cache.get(athleteId);
            if (cached != null &&
                Instant.now().isBefore(cached.createdAt().plusSeconds(CACHE_MINUTES * 60))) {
                log.info("Respuesta Gemini desde caché (post-lock) para atleta: {}", athleteId);
                return cached.result();
            }
            return callGeminiApi(athleteId, athleteName, recentActivities, stats, sportBreakdown);
        } finally {
            lock.unlock();
        }
    }

    private String callGeminiApi(String athleteId,
                                  String athleteName,
                                  JsonNode recentActivities,
                                  JsonNode stats,
                                  List<Map<String, Object>> sportBreakdown) {

        String prompt = buildPrompt(athleteId, athleteName, recentActivities, stats, sportBreakdown);

        Map<String, Object> body = Map.of(
            "contents", List.of(Map.of("parts", List.of(Map.of("text", prompt)))),
            "generationConfig", Map.of(
                "maxOutputTokens", 3000,
                "temperature", 0.8
            )
        );

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        try {
            log.info("Llamando a Gemini API para atleta: {}", athleteId);
            ResponseEntity<String> response = rest.exchange(
                    GEMINI_URL + apiKey,
                    HttpMethod.POST,
                    new HttpEntity<>(body, headers),
                    String.class
            );
            log.info("Respuesta Gemini status: {}", response.getStatusCode());
            JsonNode root = om.readTree(response.getBody());
            String result = extractTextFromNode(root);
            if (!result.contains("\u23F3") && !result.contains("\u26A0")) {
                cache.put(athleteId, new CacheEntry(result, Instant.now()));
            }
            return result;
        } catch (org.springframework.web.client.HttpClientErrorException e) {
            log.error("Error HTTP de Gemini: {} - {}", e.getStatusCode(), e.getResponseBodyAsString());
            cache.remove(athleteId);
            if (e.getStatusCode().value() == 429) {
                return "<em>\u23F3 Limite de la API de IA alcanzado. Recarga la pagina en unos minutos.</em>";
            }
            return "<em>\u26A0 Error de la API de IA (" + e.getStatusCode().value() + ").</em>";
        } catch (Exception e) {
            log.error("Excepcion al llamar a Gemini: {}", e.getMessage(), e);
            cache.remove(athleteId);
            String msg = e.getMessage();
            if (msg != null && msg.contains("429")) {
                return "<em>\u23F3 Limite de la API de IA alcanzado. Recarga la pagina en unos minutos.</em>";
            }
            return "<em>\u26A0 No se pudo obtener el analisis de IA.</em>";
        }
    }

    private String extractTextFromNode(JsonNode root) {
        if (root == null) return "<em>Sin respuesta de IA.</em>";
        try {
            JsonNode candidate = root.path("candidates").get(0);
            String finishReason = candidate.path("finishReason").asText("UNKNOWN");
            log.info("Gemini finishReason: {}", finishReason);
            boolean truncated = "MAX_TOKENS".equals(finishReason);
            if (truncated) {
                log.warn("Respuesta de Gemini truncada por MAX_TOKENS");
            }
            JsonNode parts = candidate.path("content").path("parts");
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : parts) {
                String t = part.path("text").asText("");
                if (!t.isBlank()) sb.append(t);
            }
            String text = sb.toString().trim();
            if (text.isBlank()) return "<em>Respuesta vacia de IA.</em>";
            // Si la respuesta fue truncada, completar visualmente la ultima linea
            if (truncated) {
                // Asegurarse de que no queda una frase a medias sin cerrar negrita
                if (text.chars().filter(c -> c == '*').count() % 2 != 0) {
                    text += "**";
                }
                text += "\n\n_(Respuesta completa — si se ve cortada recarga la pagina)_";
            }
            return markdownToHtml(text);
        } catch (Exception e) {
            log.error("Error extrayendo texto de Gemini: {}", e.getMessage());
            return "<em>Error al procesar la respuesta de IA.</em>";
        }
    }

    private String buildPrompt(String athleteId,
                                String athleteName,
                                JsonNode recentActivities,
                                JsonNode stats,
                                List<Map<String, Object>> sportBreakdown) {
        StringBuilder sb = new StringBuilder();

        // Contexto del perfil del usuario (si existe)
        String profileCtx = buildProfileContext(athleteId);
        if (!profileCtx.isBlank()) {
            sb.append(profileCtx).append("\n");
        }

        sb.append("Analiza el perfil deportivo de ").append(athleteName).append(" basado en sus datos de Strava.\n\n");

        // Stats YTD
        JsonNode ytdRun  = stats.path("ytd_run_totals");
        JsonNode ytdRide = stats.path("ytd_ride_totals");
        double runKm  = ytdRun.path("distance").asDouble(0) / 1000.0;
        double rideKm = ytdRide.path("distance").asDouble(0) / 1000.0;
        int runCount  = ytdRun.path("count").asInt(0);
        int rideCount = ytdRide.path("count").asInt(0);
        int runTimeSec  = ytdRun.path("moving_time").asInt(0);

        sb.append("Estadisticas ano en curso:\n");
        sb.append(String.format("- Running: %.1f km en %d actividades\n", runKm, runCount));
        sb.append(String.format("- Ciclismo: %.1f km en %d actividades\n", rideKm, rideCount));
        if (runTimeSec > 0 && runKm > 0) {
            double paceMinKm = (runTimeSec / 60.0) / runKm;
            sb.append(String.format("- Ritmo medio running: %.1f min/km\n", paceMinKm));
        }

        // Deportes practicados
        sb.append("\nDeportes practicados (ultimas 20 actividades):\n");
        for (var entry : sportBreakdown) {
            sb.append("- ").append(entry.get("sport")).append(": ").append(entry.get("count")).append(" veces\n");
        }

        // Ultimas actividades destacadas
        sb.append("\nUltimas actividades:\n");
        int count = 0;
        for (JsonNode act : recentActivities) {
            if (count++ >= 5) break;
            String sport = act.path("sport_type").asText(act.path("type").asText("?"));
            String actName = act.path("name").asText("Actividad");
            double distKm = act.path("distance").asDouble(0) / 1000.0;
            int movSec    = act.path("moving_time").asInt(0);
            double elev   = act.path("total_elevation_gain").asDouble(0);
            sb.append(String.format("- %s (%s): %.1f km, %s, %.0f m desnivel\n",
                    actName, sport, distKm, formatDuration(movSec), elev));
        }

        sb.append("\nIMPORTANTE: Responde DIRECTAMENTE con el analisis, sin frases introductorias. ");
        sb.append("Usa espanol informal con emojis. Estructura exacta:\n\n");
        sb.append("\uD83C\uDFC6 **Perfil deportivo:** (2 frases describiendo su estilo de entrenamiento)\n");
        sb.append("\u26A1 **Fortaleza principal:** (1 frase sobre su punto fuerte)\n");
        sb.append("\uD83D\uDCC8 **Progresion:** (1 observacion sobre su consistencia o mejora)\n");
        sb.append("\uD83D\uDCA1 **Consejo personalizado:** (1 consejo especifico basado en sus datos)\n");
        sb.append("\uD83C\uDFAF **Proximo reto:** (1 desafio o objetivo que le vendria bien segun sus datos)");

        return sb.toString();
    }

    // ── Análisis de actividad individual ─────────────────────────

    public String analyzeActivity(String activityId, JsonNode activity, String athleteId) {
        String cacheKey = "activity_" + activityId;
        CacheEntry cached = cache.get(cacheKey);
        if (cached != null && Instant.now().isBefore(cached.createdAt().plusSeconds(CACHE_MINUTES * 60))) {
            return cached.result();
        }
        ReentrantLock lock = userLocks.computeIfAbsent(cacheKey, k -> new ReentrantLock());
        lock.lock();
        try {
            cached = cache.get(cacheKey);
            if (cached != null && Instant.now().isBefore(cached.createdAt().plusSeconds(CACHE_MINUTES * 60))) {
                return cached.result();
            }
            String profileCtx = buildProfileContext(athleteId);
            String prompt = (profileCtx.isBlank() ? "" : profileCtx + "\n") + buildActivityPrompt(activity);
            String result = callGeminiRaw(cacheKey, prompt);
            return result;
        } finally {
            lock.unlock();
        }
    }

    // ── Análisis de día ───────────────────────────────────────────

    public String analyzeDaySummary(String dayKey, List<JsonNode> activities, String athleteId) {
        String cacheKey = "day_" + dayKey;
        CacheEntry cached = cache.get(cacheKey);
        if (cached != null && Instant.now().isBefore(cached.createdAt().plusSeconds(CACHE_MINUTES * 60))) {
            return cached.result();
        }
        ReentrantLock lock = userLocks.computeIfAbsent(cacheKey, k -> new ReentrantLock());
        lock.lock();
        try {
            cached = cache.get(cacheKey);
            if (cached != null && Instant.now().isBefore(cached.createdAt().plusSeconds(CACHE_MINUTES * 60))) {
                return cached.result();
            }
            String profileCtx = buildProfileContext(athleteId);
            String prompt = (profileCtx.isBlank() ? "" : profileCtx + "\n") + buildDayPrompt(dayKey, activities);
            String result = callGeminiRaw(cacheKey, prompt);
            return result;
        } finally {
            lock.unlock();
        }
    }

    // ── Llamada genérica a Gemini ─────────────────────────────────

    private String callGeminiRaw(String cacheKey, String prompt) {
        Map<String, Object> body = Map.of(
            "contents", List.of(Map.of("parts", List.of(Map.of("text", prompt)))),
            "generationConfig", Map.of("maxOutputTokens", 3000, "temperature", 0.8)
        );
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            log.info("Llamando a Gemini API para clave: {}", cacheKey);
            ResponseEntity<String> response = rest.exchange(
                    GEMINI_URL + apiKey, HttpMethod.POST,
                    new HttpEntity<>(body, headers), String.class);
            JsonNode root = om.readTree(response.getBody());
            String result = extractTextFromNode(root);
            if (!result.contains("\u23F3") && !result.contains("\u26A0")) {
                cache.put(cacheKey, new CacheEntry(result, Instant.now()));
            }
            return result;
        } catch (org.springframework.web.client.HttpClientErrorException e) {
            cache.remove(cacheKey);
            if (e.getStatusCode().value() == 429)
                return "<em>\u23F3 Limite de la API de IA alcanzado. Recarga en unos minutos.</em>";
            return "<em>\u26A0 Error de la API de IA (" + e.getStatusCode().value() + ").</em>";
        } catch (Exception e) {
            cache.remove(cacheKey);
            return "<em>\u26A0 No se pudo obtener el analisis de IA.</em>";
        }
    }

    // ── Prompt actividad individual ───────────────────────────────

    private String buildActivityPrompt(JsonNode a) {
        String name      = a.path("name").asText("Actividad");
        String sport     = a.path("sport_type").asText(a.path("type").asText("Unknown"));
        double distKm    = a.path("distance").asDouble(0) / 1000.0;
        int    movSec    = a.path("moving_time").asInt(0);
        int    elapsedSec= a.path("elapsed_time").asInt(0);
        double elevM     = a.path("total_elevation_gain").asDouble(0);
        double maxElev   = a.path("elev_high").asDouble(0);
        double minElev   = a.path("elev_low").asDouble(0);
        double avgSpeed  = a.path("average_speed").asDouble(0) * 3.6;
        double maxSpeed  = a.path("max_speed").asDouble(0) * 3.6;
        int    avgHr     = a.path("average_heartrate").asInt(0);
        int    maxHr     = a.path("max_heartrate").asInt(0);
        int    kudos     = a.path("kudos_count").asInt(0);
        double avgWatts  = a.path("average_watts").asDouble(0);
        double maxWatts  = a.path("max_watts").asDouble(0);
        double weightedWatts = a.path("weighted_average_watts").asDouble(0);
        String date      = a.path("start_date_local").asText("").replace("T", " ").replace("Z", "");
        String desc      = a.path("description").asText("");
        int    sufferScore = a.path("suffer_score").asInt(0);
        double calories  = a.path("calories").asDouble(0);
        double tempC     = a.path("average_temp").asDouble(-999);
        int    stoppedSec= elapsedSec - movSec;
        String gear      = a.path("gear").path("name").asText("");
        double avgCadence= a.path("average_cadence").asDouble(0);

        StringBuilder sb = new StringBuilder();
        sb.append("Analiza en detalle esta actividad de Strava:\n\n");
        sb.append("Nombre: ").append(name).append("\n");
        sb.append("Deporte: ").append(sport).append("\n");
        sb.append("Fecha: ").append(date).append("\n");
        if (!desc.isBlank()) sb.append("Descripcion del atleta: ").append(desc).append("\n");
        if (!gear.isBlank()) sb.append("Material/zapatillas: ").append(gear).append("\n");
        if (tempC > -999) sb.append(String.format("Temperatura: %.0f °C\n", tempC));

        sb.append("\n--- Metricas principales ---\n");
        sb.append(String.format("Distancia: %.2f km\n", distKm));
        sb.append("Tiempo en movimiento: ").append(formatDuration(movSec)).append("\n");
        sb.append("Tiempo total (con paradas): ").append(formatDuration(elapsedSec)).append("\n");
        if (stoppedSec > 30) {
            sb.append("Tiempo parado: ").append(formatDuration(stoppedSec)).append("\n");
        }
        if (distKm > 0 && movSec > 0) {
            double pace = (movSec / 60.0) / distKm;
            sb.append(String.format("Ritmo medio: %.2f min/km\n", pace));
        }
        sb.append(String.format("Velocidad media: %.1f km/h\n", avgSpeed));
        sb.append(String.format("Velocidad maxima: %.1f km/h\n", maxSpeed));
        sb.append(String.format("Desnivel positivo: %.0f m\n", elevM));
        if (maxElev > 0) sb.append(String.format("Altitud maxima / minima: %.0f m / %.0f m\n", maxElev, minElev));

        if (avgHr > 0) {
            sb.append("\n--- Frecuencia cardiaca ---\n");
            sb.append("FC media: ").append(avgHr).append(" ppm\n");
            sb.append("FC maxima: ").append(maxHr).append(" ppm\n");
        }

        if (avgWatts > 0) {
            sb.append("\n--- Potencia ---\n");
            sb.append(String.format("Potencia media: %.0f W\n", avgWatts));
            if (weightedWatts > 0) sb.append(String.format("Potencia normalizada: %.0f W\n", weightedWatts));
            if (maxWatts > 0) sb.append(String.format("Potencia maxima: %.0f W\n", maxWatts));
        }

        if (avgCadence > 0) sb.append(String.format("Cadencia media: %.0f rpm/spm\n", avgCadence));
        if (sufferScore > 0) sb.append("Suffer score (carga percibida): ").append(sufferScore).append("\n");
        if (calories > 0) sb.append(String.format("Calorias: %.0f kcal\n", calories));
        sb.append("Kudos recibidos: ").append(kudos).append("\n");

        // Splits por km — los datos mas ricos para analisis
        JsonNode splits = a.path("splits_metric");
        if (splits.isArray() && splits.size() > 0) {
            sb.append("\n--- Splits por kilometro ---\n");
            int kmNum = 1;
            double bestPace = Double.MAX_VALUE;
            double worstPace = 0;
            int bestKm = 1, worstKm = 1;
            for (JsonNode s : splits) {
                double sp  = s.path("average_speed").asDouble(0);
                int    ms  = s.path("moving_time").asInt(0);
                double elev= s.path("elevation_difference").asDouble(0);
                int    hr  = s.path("average_heartrate").asInt(0);
                String pace= "-";
                double paceVal = 0;
                if (sp > 0) {
                    int secPerKm = (int)(1000.0 / sp);
                    paceVal = secPerKm;
                    pace = (secPerKm / 60) + ":" + String.format("%02d", secPerKm % 60) + " min/km";
                    if (paceVal < bestPace)  { bestPace  = paceVal; bestKm  = kmNum; }
                    if (paceVal > worstPace) { worstPace = paceVal; worstKm = kmNum; }
                }
                sb.append(String.format("  Km %d: %s, %s", kmNum, pace, formatDuration(ms)));
                if (elev != 0) sb.append(String.format(", desnivel %.1f m", elev));
                if (hr > 0) sb.append(", FC ").append(hr).append(" ppm");
                sb.append("\n");
                kmNum++;
            }
            if (bestPace < Double.MAX_VALUE && kmNum > 3) {
                sb.append(String.format("  -> Km mas rapido: Km %d | Km mas lento: Km %d\n", bestKm, worstKm));
            }
        }

        // Zonas de frecuencia cardiaca si vienen en la respuesta
        JsonNode hrZones = a.path("zones");
        if (!hrZones.isMissingNode() && hrZones.isObject()) {
            JsonNode heartRate = hrZones.path("heart_rate");
            if (heartRate.isObject()) {
                sb.append("\n--- Zonas de FC ---\n");
                JsonNode distribution = heartRate.path("distribution_buckets");
                if (distribution.isArray()) {
                    String[] zoneNames = {"Z1 (recuperacion)", "Z2 (aerobico)", "Z3 (tempo)", "Z4 (umbral)", "Z5 (maximo)"};
                    int z = 0;
                    for (JsonNode bucket : distribution) {
                        int secs = bucket.path("time").asInt(0);
                        if (secs > 0 && z < zoneNames.length) {
                            sb.append(String.format("  %s: %s\n", zoneNames[z], formatDuration(secs)));
                        }
                        z++;
                    }
                }
            }
        }

        sb.append("\nIMPORTANTE: Responde DIRECTAMENTE, sin frases introductorias. ");
        sb.append("Usa espanol informal con emojis. Estructura exacta:\n\n");
        sb.append("\uD83D\uDCCA **Resumen:** (1-2 frases describiendo como fue la actividad)\n");
        sb.append("\uD83D\uDCAA **Esfuerzo:** (valora el nivel de esfuerzo con FC, ritmo, desnivel y splits)\n");
        sb.append("\u2728 **Lo mejor:** (el punto mas destacable de esta sesion)\n");
        sb.append("\uD83D\uDCA1 **Consejo:** (1 consejo concreto basado en los datos, especialmente los splits)\n");
        sb.append("\uD83C\uDFAF **Siguiente paso:** (que tipo de entrenamiento seria ideal hacer despues)");
        return sb.toString();
    }

    // ── Prompt resumen de día ─────────────────────────────────────

    private String buildDayPrompt(String date, List<JsonNode> activities) {
        StringBuilder sb = new StringBuilder();
        sb.append("Analiza el dia deportivo completo del ").append(date).append(":\n\n");
        double totalDist = 0; int totalSec = 0; double totalElev = 0;
        for (int i = 0; i < activities.size(); i++) {
            JsonNode a = activities.get(i);
            String sport  = a.path("sport_type").asText(a.path("type").asText("?"));
            String name   = a.path("name").asText("Actividad");
            double distKm = a.path("distance").asDouble(0) / 1000.0;
            int movSec    = a.path("moving_time").asInt(0);
            double elevM  = a.path("total_elevation_gain").asDouble(0);
            int avgHr     = a.path("average_heartrate").asInt(0);
            sb.append("Actividad ").append(i + 1).append(": ")
              .append(name).append(" (").append(sport).append(")\n");
            sb.append(String.format("  - %.2f km, %s, %.0f m desnivel", distKm, formatDuration(movSec), elevM));
            if (avgHr > 0) sb.append(", FC media ").append(avgHr).append(" ppm");
            sb.append("\n");
            totalDist += distKm; totalSec += movSec; totalElev += elevM;
        }
        sb.append(String.format("\nTotales del dia: %.2f km, %s, %.0f m desnivel\n",
                totalDist, formatDuration(totalSec), totalElev));

        sb.append("\nIMPORTANTE: Responde DIRECTAMENTE, sin frases introductorias. ");
        sb.append("Usa espanol informal con emojis. Estructura exacta:\n\n");
        sb.append("\uD83D\uDCC6 **Dia deportivo:** (describe como fue el dia en conjunto)\n");
        sb.append("\uD83D\uDD25 **Intensidad total:** (valora la carga del dia)\n");
        sb.append("\u2705 **Aciertos:** (que hizo bien este dia)\n");
        sb.append("\uD83D\uDCA1 **Consejo de recuperacion:** (que deberia hacer las proximas horas/dia)\n");
        sb.append("\uD83C\uDFAF **Objetivo del dia siguiente:** (que entrenamiento recomiendas manana)");
        return sb.toString();
    }

    private String formatDuration(int totalSeconds) {
        if (totalSeconds <= 0) return "0:00";
        int hours   = totalSeconds / 3600;
        int minutes = (totalSeconds % 3600) / 60;
        int secs    = totalSeconds % 60;
        if (hours > 0) return hours + "h " + String.format("%02d", minutes) + "m";
        return minutes + ":" + String.format("%02d", secs);
    }

    private String markdownToHtml(String text) {
        if (text == null) return "";
        return text
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replaceAll("\\*\\*(.+?)\\*\\*", "<strong>$1</strong>")
                .replaceAll("\\*(.+?)\\*", "<em>$1</em>")
                .replaceAll("#{1,3} (.+)", "<strong>$1</strong>")
                .replace("\n", "<br/>");
    }

    // ── Prompt personalizado para una actividad ───────────────────

    public String askCustomPromptActivity(String userPrompt, String activityId, JsonNode a, String athleteId) {
        String name    = a.path("name").asText("Actividad");
        String sport   = a.path("sport_type").asText(a.path("type").asText("?"));
        double distKm  = a.path("distance").asDouble(0) / 1000.0;
        int movSec     = a.path("moving_time").asInt(0);
        double elevM   = a.path("total_elevation_gain").asDouble(0);
        double avgSpeed= a.path("average_speed").asDouble(0) * 3.6;
        double maxSpeed= a.path("max_speed").asDouble(0) * 3.6;
        int avgHr      = a.path("average_heartrate").asInt(0);
        int maxHr      = a.path("max_heartrate").asInt(0);
        double calories= a.path("calories").asDouble(0);
        double avgWatts= a.path("average_watts").asDouble(0);
        int sufferScore= a.path("suffer_score").asInt(0);
        String date    = a.path("start_date_local").asText("").replace("T", " ").replace("Z", "");

        StringBuilder sb = new StringBuilder();
        sb.append("El usuario tiene una pregunta sobre su actividad de Strava. Responde usando los datos reales de la actividad.\n\n");
        sb.append("=== DATOS DE LA ACTIVIDAD ===\n");
        sb.append("Nombre: ").append(name).append("\n");
        sb.append("Deporte: ").append(sport).append("\n");
        sb.append("Fecha: ").append(date).append("\n");
        sb.append(String.format("Distancia: %.2f km\n", distKm));
        sb.append("Tiempo en movimiento: ").append(formatDuration(movSec)).append("\n");
        if (distKm > 0 && movSec > 0) {
            double pace = (movSec / 60.0) / distKm;
            sb.append(String.format("Ritmo medio: %.2f min/km\n", pace));
        }
        sb.append(String.format("Velocidad media: %.1f km/h\n", avgSpeed));
        sb.append(String.format("Velocidad maxima: %.1f km/h\n", maxSpeed));
        sb.append(String.format("Desnivel positivo: %.0f m\n", elevM));
        if (avgHr > 0) sb.append("FC media / maxima: ").append(avgHr).append(" / ").append(maxHr).append(" ppm\n");
        if (avgWatts > 0) sb.append(String.format("Potencia media: %.0f W\n", avgWatts));
        if (sufferScore > 0) sb.append("Suffer score: ").append(sufferScore).append("\n");
        if (calories > 0) sb.append(String.format("Calorias: %.0f kcal\n", calories));
        sb.append("\n=== PREGUNTA DEL USUARIO ===\n");
        sb.append(userPrompt).append("\n\n");
        sb.append("Responde en espanol informal, con emojis y de forma concisa (maximo 200 palabras). Basa toda tu respuesta en los datos reales de la actividad.");

        String profileCtx = buildProfileContext(athleteId);
        if (!profileCtx.isBlank()) {
            sb.insert(0, profileCtx + "\n");
        }

        String cacheKey = "custom_act_" + activityId + "_" + userPrompt.hashCode();
        return callGeminiRaw(cacheKey, sb.toString());
    }

    // ── Prompt personalizado para un día del calendario ───────────

    public String askCustomPromptDay(String userPrompt, String dayKey, List<JsonNode> activities, String athleteId) {
        StringBuilder sb = new StringBuilder();
        sb.append("El usuario tiene una pregunta sobre su dia deportivo del ").append(dayKey).append(". Responde usando los datos reales.\n\n");
        sb.append("=== DATOS DEL DIA ===\n");
        double totalDist = 0; int totalSec = 0; double totalElev = 0;
        for (int i = 0; i < activities.size(); i++) {
            JsonNode a = activities.get(i);
            String sport  = a.path("sport_type").asText(a.path("type").asText("?"));
            String name   = a.path("name").asText("Actividad");
            double distKm = a.path("distance").asDouble(0) / 1000.0;
            int movSec    = a.path("moving_time").asInt(0);
            double elevM  = a.path("total_elevation_gain").asDouble(0);
            int avgHr     = a.path("average_heartrate").asInt(0);
            sb.append("Actividad ").append(i + 1).append(": ")
              .append(name).append(" (").append(sport).append(")\n");
            sb.append(String.format("  - %.2f km, %s, %.0f m desnivel", distKm, formatDuration(movSec), elevM));
            if (avgHr > 0) sb.append(", FC media ").append(avgHr).append(" ppm");
            sb.append("\n");
            totalDist += distKm; totalSec += movSec; totalElev += elevM;
        }
        sb.append(String.format("\nTotales: %.2f km, %s, %.0f m desnivel\n",
                totalDist, formatDuration(totalSec), totalElev));
        sb.append("\n=== PREGUNTA DEL USUARIO ===\n");
        sb.append(userPrompt).append("\n\n");
        sb.append("Responde en espanol informal, con emojis y de forma concisa (maximo 200 palabras). Basa toda tu respuesta en los datos reales del dia.");

        String profileCtx = buildProfileContext(athleteId);
        if (!profileCtx.isBlank()) {
            sb.insert(0, profileCtx + "\n");
        }

        String cacheKey = "custom_day_" + dayKey + "_" + userPrompt.hashCode();
        return callGeminiRaw(cacheKey, sb.toString());
    }

    // ── Chat libre con contexto completo ─────────────────────────

    /**
     * Responde una pregunta libre del usuario inyectando su perfil personal
     * y sus estadísticas/actividades de Strava como contexto.
     */
    public String askFreeChat(String userMessage,
                              String athleteId,
                              String athleteName,
                              JsonNode stats,
                              JsonNode recentActivities,
                              List<Map<String, Object>> sportBreakdown) {

        StringBuilder sb = new StringBuilder();

        // Perfil personal del atleta
        String profileCtx = buildProfileContext(athleteId);
        if (!profileCtx.isBlank()) {
            sb.append(profileCtx).append("\n");
        }

        // Estadísticas de Strava
        sb.append("=== DATOS DEPORTIVOS DE ").append(athleteName.toUpperCase()).append(" ===\n");

        JsonNode ytdRun  = stats.path("ytd_run_totals");
        JsonNode ytdRide = stats.path("ytd_ride_totals");
        JsonNode ytdSwim = stats.path("ytd_swim_totals");
        double runKm  = ytdRun.path("distance").asDouble(0) / 1000.0;
        double rideKm = ytdRide.path("distance").asDouble(0) / 1000.0;
        double swimKm = ytdSwim.path("distance").asDouble(0) / 1000.0;

        sb.append("\nEstadísticas año en curso:\n");
        sb.append(String.format("- Running: %.1f km en %d actividades\n", runKm, ytdRun.path("count").asInt(0)));
        sb.append(String.format("- Ciclismo: %.1f km en %d actividades\n", rideKm, ytdRide.path("count").asInt(0)));
        sb.append(String.format("- Natación: %.1f km en %d actividades\n", swimKm, ytdSwim.path("count").asInt(0)));

        int runTimeSec = ytdRun.path("moving_time").asInt(0);
        if (runTimeSec > 0 && runKm > 0) {
            double paceMinKm = (runTimeSec / 60.0) / runKm;
            sb.append(String.format("- Ritmo medio running: %.1f min/km\n", paceMinKm));
        }

        // All-time
        JsonNode allRun  = stats.path("all_run_totals");
        JsonNode allRide = stats.path("all_ride_totals");
        sb.append(String.format("\nHistórico total: %.0f km running, %.0f km ciclismo\n",
                allRun.path("distance").asDouble(0) / 1000.0,
                allRide.path("distance").asDouble(0) / 1000.0));

        // Deportes practicados
        sb.append("\nDeportes practicados (últimas 20 actividades):\n");
        for (var entry : sportBreakdown) {
            sb.append("- ").append(entry.get("sport")).append(": ").append(entry.get("count")).append(" veces\n");
        }

        // Últimas actividades
        sb.append("\nÚltimas actividades:\n");
        int count = 0;
        for (JsonNode act : recentActivities) {
            if (count++ >= 8) break;
            String sport = act.path("sport_type").asText(act.path("type").asText("?"));
            String actName = act.path("name").asText("Actividad");
            double distKm = act.path("distance").asDouble(0) / 1000.0;
            int movSec    = act.path("moving_time").asInt(0);
            double elev   = act.path("total_elevation_gain").asDouble(0);
            int avgHr     = act.path("average_heartrate").asInt(0);
            sb.append(String.format("- %s (%s): %.1f km, %s, %.0f m desnivel",
                    actName, sport, distKm, formatDuration(movSec), elev));
            if (avgHr > 0) sb.append(", FC media ").append(avgHr).append(" ppm");
            sb.append("\n");
        }

        sb.append("\n=== PREGUNTA DEL USUARIO ===\n");
        sb.append(userMessage).append("\n\n");
        sb.append("Responde en español informal con emojis. ");
        sb.append("USA los datos reales del atleta (perfil, peso, edad, altura, estadísticas y actividades) para personalizar tu respuesta. ");
        sb.append("Sé conciso pero completo (máximo 400 palabras). ");
        sb.append("Si la pregunta es sobre nutrición, lesiones o salud, recuerda que no eres médico y recomienda consultar un profesional.");

        String cacheKey = "chat_" + athleteId + "_" + userMessage.hashCode();
        return callGeminiRaw(cacheKey, sb.toString());
    }

    // ── Contexto del perfil de usuario ───────────────────────────

    /**
     * Genera un bloque de texto con los datos del perfil del usuario
     * para inyectar en cualquier prompt de Gemini.
     */
    String buildProfileContext(String athleteId) {
        if (athleteId == null) return "";
        return profileRepo.findById(athleteId)
                .filter(UserProfile::hasAnyData)
                .map(p -> {
                    StringBuilder sb = new StringBuilder();
                    sb.append("\n=== PERFIL DEL ATLETA ===\n");
                    if (p.getAge() != null)           sb.append("Edad: ").append(p.getAge()).append(" años\n");
                    if (p.getGender() != null)        sb.append("Género: ").append(
                            switch(p.getGender()) { case "M" -> "Hombre"; case "F" -> "Mujer"; default -> p.getGender(); }
                    ).append("\n");
                    if (p.getWeightKg() != null)      sb.append(String.format("Peso: %.1f kg\n", p.getWeightKg()));
                    if (p.getHeightCm() != null)      sb.append("Altura: ").append(p.getHeightCm()).append(" cm\n");
                    if (p.getTrainingLevel() != null) sb.append("Nivel de entrenamiento: ").append(p.getTrainingLevel()).append("\n");
                    if (p.getWeeklyHours() != null)   sb.append("Horas de entreno semanales: ").append(p.getWeeklyHours()).append("\n");
                    if (p.getInjuries() != null)      sb.append("Lesiones / historial: ").append(p.getInjuries()).append("\n");
                    if (p.getMainGoal() != null)      sb.append("OBJETIVO PRINCIPAL: ").append(p.getMainGoal()).append("\n");
                    if (p.getGeminiInstructions() != null) {
                        sb.append("\nINSTRUCCIONES PERSONALES DEL ATLETA (síguelas siempre):\n");
                        sb.append(p.getGeminiInstructions()).append("\n");
                    }
                    return sb.toString();
                })
                .orElse("");
    }
}
