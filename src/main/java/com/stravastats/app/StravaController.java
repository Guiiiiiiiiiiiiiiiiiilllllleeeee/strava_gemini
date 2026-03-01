package com.stravastats.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.client.RestTemplate;

import jakarta.servlet.http.HttpSession;
import java.util.*;
import java.util.stream.Collectors;

@Controller
public class StravaController {

    private final RestTemplate rest = new RestTemplate();
    private final ObjectMapper mapper = new ObjectMapper();
    private final GeminiService gemini;

    private static final String STRAVA_API = "https://www.strava.com/api/v3";

    public StravaController(GeminiService gemini) {
        this.gemini = gemini;
    }

    @GetMapping("/")
    public String dashboard(@AuthenticationPrincipal OAuth2User user,
                            @RegisteredOAuth2AuthorizedClient("strava") OAuth2AuthorizedClient client,
                            Model model,
                            HttpSession session) {

        String token = client.getAccessToken().getTokenValue();

        // ── Perfil del atleta ──────────────────────────────────────
        JsonNode athlete = fetchJson(token, STRAVA_API + "/athlete");
        String athleteId = athlete.path("id").asText(user.getName());

        String firstName = athlete.path("firstname").asText("");
        String lastName  = athlete.path("lastname").asText("");
        String name = (firstName + " " + lastName).trim();
        if (name.isBlank()) name = athleteId;
        model.addAttribute("userName", name);

        String avatar = athlete.path("profile").asText("");
        // Strava devuelve "avatar/athlete/large.png" como perfil por defecto
        if (avatar.contains("avatar/athlete")) avatar = "";
        model.addAttribute("avatarUrl", avatar);

        String city    = athlete.path("city").asText("");
        String country = athlete.path("country").asText("");
        String location = List.of(city, country).stream()
                .filter(s -> !s.isBlank()).collect(Collectors.joining(", "));
        model.addAttribute("location", location);

        int followersCount = athlete.path("follower_count").asInt(0);
        int followingCount = athlete.path("friend_count").asInt(0);
        model.addAttribute("followers", followersCount);
        model.addAttribute("following", followingCount);

        // ── Estadísticas del atleta ────────────────────────────────
        JsonNode stats = fetchJson(token, STRAVA_API + "/athletes/" + athleteId + "/stats");

        // Totales YTD (año en curso)
        JsonNode ytdRun   = stats.path("ytd_run_totals");
        JsonNode ytdRide  = stats.path("ytd_ride_totals");
        JsonNode ytdSwim  = stats.path("ytd_swim_totals");

        double ytdRunKm    = ytdRun.path("distance").asDouble(0) / 1000.0;
        double ytdRideKm   = ytdRide.path("distance").asDouble(0) / 1000.0;
        double ytdSwimKm   = ytdSwim.path("distance").asDouble(0) / 1000.0;
        int    ytdRunCount = ytdRun.path("count").asInt(0);
        int    ytdRideCount= ytdRide.path("count").asInt(0);
        int    ytdSwimCount= ytdSwim.path("count").asInt(0);

        model.addAttribute("ytdRunKm",    String.format("%.1f", ytdRunKm));
        model.addAttribute("ytdRideKm",   String.format("%.1f", ytdRideKm));
        model.addAttribute("ytdSwimKm",   String.format("%.1f", ytdSwimKm));
        model.addAttribute("ytdRunCount",  ytdRunCount);
        model.addAttribute("ytdRideCount", ytdRideCount);
        model.addAttribute("ytdSwimCount", ytdSwimCount);

        // Totales all-time
        JsonNode allRun  = stats.path("all_run_totals");
        JsonNode allRide = stats.path("all_ride_totals");
        double allRunKm  = allRun.path("distance").asDouble(0) / 1000.0;
        double allRideKm = allRide.path("distance").asDouble(0) / 1000.0;
        model.addAttribute("allRunKm",  String.format("%.0f", allRunKm));
        model.addAttribute("allRideKm", String.format("%.0f", allRideKm));

        // ── Actividades recientes (últimas 20) ─────────────────────
        JsonNode activitiesRaw = fetchJson(token,
                STRAVA_API + "/athlete/activities?per_page=20&page=1");

        ArrayNode activities = mapper.createArrayNode();
        Map<String, Long> sportCount = new LinkedHashMap<>();
        Map<String, Double> sportDistance = new LinkedHashMap<>();
        List<Map<String, Object>> distanceData = new ArrayList<>();
        List<Map<String, Object>> paceData     = new ArrayList<>();

        double totalElevation = 0;
        double totalDistance  = 0;
        int    totalMovingTimeSec = 0;
        int    activityCount  = 0;

        for (JsonNode act : activitiesRaw) {
            if (!act.isObject()) continue;
            ObjectNode enriched = (ObjectNode) mapper.valueToTree(act);

            double distM    = act.path("distance").asDouble(0);
            double distKm   = distM / 1000.0;
            int    movSec   = act.path("moving_time").asInt(0);
            double elevM    = act.path("total_elevation_gain").asDouble(0);
            String sport    = act.path("sport_type").asText(act.path("type").asText("Other"));
            String actName  = act.path("name").asText("Actividad");
            String dateStr  = act.path("start_date_local").asText("").replace("T", " ").replace("Z", "");

            // Formatear distancia
            enriched.put("distanceKm", String.format("%.2f", distKm));
            // Formatear tiempo
            enriched.put("movingTimeFmt", formatDuration(movSec));
            // Formatear elevación
            enriched.put("elevationFmt", String.format("%.0f m", elevM));
            // Emoji por deporte
            enriched.put("sportEmoji", sportEmoji(sport));
            enriched.put("dateShort", dateStr.length() > 10 ? dateStr.substring(0, 10) : dateStr);

            // Ritmo (solo para running/walking)
            if (distM > 0 && movSec > 0 && isRunLike(sport)) {
                double paceSecPerKm = (movSec / distKm);
                enriched.put("paceFmt", formatPace((int) paceSecPerKm));
            } else {
                enriched.put("paceFmt", "");
            }

            activities.add(enriched);

            // Acumulados para stats
            sportCount.merge(sport, 1L, Long::sum);
            sportDistance.merge(sport, distKm, Double::sum);
            totalElevation    += elevM;
            totalDistance     += distKm;
            totalMovingTimeSec+= movSec;
            activityCount++;

            // Para gráficas (primeras 10)
            if (activityCount <= 10) {
                Map<String, Object> dd = new HashMap<>();
                dd.put("name", actName.length() > 15 ? actName.substring(0, 15) + "..." : actName);
                dd.put("distance", Math.round(distKm * 10.0) / 10.0);
                distanceData.add(dd);

                if (distM > 0 && movSec > 0 && isRunLike(sport)) {
                    Map<String, Object> pd = new HashMap<>();
                    pd.put("name", actName.length() > 15 ? actName.substring(0, 15) + "..." : actName);
                    double paceMinKm = (movSec / 60.0) / distKm;
                    pd.put("pace", Math.round(paceMinKm * 10.0) / 10.0);
                    paceData.add(pd);
                }
            }
        }

        model.addAttribute("recentActivities", activities);

        // Stats resumen
        model.addAttribute("totalActivities", activityCount);
        model.addAttribute("totalDistanceKm", activityCount > 0 ? String.format("%.1f", totalDistance) : "0");
        model.addAttribute("totalElevation",  String.format("%.0f", totalElevation));
        model.addAttribute("totalMovingTime", formatDuration(totalMovingTimeSec));
        model.addAttribute("avgDistanceKm",
                activityCount > 0 ? String.format("%.1f", totalDistance / activityCount) : "0");

        // Deporte más practicado
        String favSport = sportCount.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey).orElse("-");
        model.addAttribute("favSport", favSport);
        model.addAttribute("favSportEmoji", sportEmoji(favSport));

        // Distribución por deporte (para gráfica de dona)
        List<Map<String, Object>> sportBreakdown = sportCount.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .map(e -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("sport", e.getKey());
                    m.put("count", e.getValue());
                    m.put("emoji", sportEmoji(e.getKey()));
                    return m;
                }).toList();
        model.addAttribute("sportBreakdown", sportBreakdown);
        model.addAttribute("distanceData", distanceData);
        model.addAttribute("paceData", paceData);

        // ── Análisis IA con Gemini ────────────────────────────────
        String sessionKey = "geminiAnalysis_" + athleteId;
        String aiAnalysis = (String) session.getAttribute(sessionKey);
        if (aiAnalysis == null || isBadAiResponse(aiAnalysis)) {
            aiAnalysis = gemini.analyzeAthlete(athleteId, name, activities, stats, sportBreakdown);
            if (!isBadAiResponse(aiAnalysis)) {
                session.setAttribute(sessionKey, aiAnalysis);
            }
        }
        model.addAttribute("aiAnalysis", aiAnalysis);

        return "dashboard";
    }

    // ── Detalle de actividad ──────────────────────────────────────

    @GetMapping("/activity/{id}")
    public String activityDetail(@AuthenticationPrincipal OAuth2User user,
                                 @RegisteredOAuth2AuthorizedClient("strava") OAuth2AuthorizedClient client,
                                 @PathVariable("id") String activityId,
                                 Model model,
                                 HttpSession session) {

        String token = client.getAccessToken().getTokenValue();

        // Perfil básico para el header
        JsonNode athlete = fetchJson(token, STRAVA_API + "/athlete");
        String athleteId = athlete.path("id").asText(user.getName());
        String firstName = athlete.path("firstname").asText("");
        String lastName  = athlete.path("lastname").asText("");
        String name = (firstName + " " + lastName).trim();
        if (name.isBlank()) name = athleteId;
        String avatar = athlete.path("profile").asText("");
        if (avatar.contains("avatar/athlete")) avatar = "";
        model.addAttribute("userName", name);
        model.addAttribute("avatarUrl", avatar);

        // Actividad completa
        JsonNode activity = fetchJson(token, STRAVA_API + "/activities/" + activityId);

        // Enriquecer con campos formateados
        double distM   = activity.path("distance").asDouble(0);
        double distKm  = distM / 1000.0;
        int movSec     = activity.path("moving_time").asInt(0);
        int elapsedSec = activity.path("elapsed_time").asInt(0);
        double elevM   = activity.path("total_elevation_gain").asDouble(0);
        double avgSpeedMs = activity.path("average_speed").asDouble(0);
        double maxSpeedMs = activity.path("max_speed").asDouble(0);
        int avgHr      = activity.path("average_heartrate").asInt(0);
        int maxHr      = activity.path("max_heartrate").asInt(0);
        String sport   = activity.path("sport_type").asText(activity.path("type").asText("Other"));
        String dateStr = activity.path("start_date_local").asText("").replace("T", " ").replace("Z", "");

        model.addAttribute("activity",       activity);
        model.addAttribute("activityId",     activityId);
        model.addAttribute("distanceKm",     String.format("%.2f", distKm));
        model.addAttribute("movingTimeFmt",  formatDuration(movSec));
        model.addAttribute("elapsedTimeFmt", formatDuration(elapsedSec));
        model.addAttribute("elevationFmt",   String.format("%.0f", elevM));
        model.addAttribute("sportEmoji",     sportEmoji(sport));
        model.addAttribute("dateStr",        dateStr);
        model.addAttribute("avgSpeedKmh",    String.format("%.1f", avgSpeedMs * 3.6));
        model.addAttribute("maxSpeedKmh",    String.format("%.1f", maxSpeedMs * 3.6));
        model.addAttribute("avgHr",          avgHr > 0 ? String.valueOf(avgHr) : "-");
        model.addAttribute("maxHr",          maxHr > 0 ? String.valueOf(maxHr) : "-");
        model.addAttribute("calories",       activity.path("calories").asDouble(0) > 0
                ? String.format("%.0f", activity.path("calories").asDouble(0)) : "-");
        model.addAttribute("sufferScore",    activity.path("suffer_score").asInt(0) > 0
                ? String.valueOf(activity.path("suffer_score").asInt(0)) : "-");
        model.addAttribute("avgWatts",       activity.path("average_watts").asDouble(0) > 0
                ? String.format("%.0f", activity.path("average_watts").asDouble(0)) : "-");
        model.addAttribute("kudos",          activity.path("kudos_count").asInt(0));

        if (distM > 0 && movSec > 0 && isRunLike(sport)) {
            model.addAttribute("paceFmt", formatPace((int)(movSec / distKm)));
        } else {
            model.addAttribute("paceFmt", "-");
        }

        // Splits (si existen) — enriquecidos en Java para evitar casts en SpEL
        JsonNode splitsRaw = activity.path("splits_metric");
        List<Map<String, Object>> splits = new ArrayList<>();
        if (splitsRaw.isArray()) {
            int idx = 1;
            for (JsonNode s : splitsRaw) {
                double sp   = s.path("average_speed").asDouble(0);
                int    ms   = s.path("moving_time").asInt(0);
                double elev = s.path("elevation_difference").asDouble(0);
                int    hr   = s.path("average_heartrate").asInt(0);

                String paceFmt = "-";
                if (sp > 0) {
                    int secPerKm = (int)(1000.0 / sp);
                    paceFmt = (secPerKm / 60) + ":" + String.format("%02d", secPerKm % 60) + "/km";
                }
                String timeFmt = (ms / 60) + ":" + String.format("%02d", ms % 60);
                String elevFmt = elev != 0 ? String.format("%.1f m", elev) : "-";
                String hrFmt   = hr > 0 ? hr + " ppm" : "-";
                int barPct     = sp > 0 ? Math.min(100, (int)(sp * 20)) : 5;

                Map<String, Object> enriched = new LinkedHashMap<>();
                enriched.put("num",     idx++);
                enriched.put("paceFmt", paceFmt);
                enriched.put("timeFmt", timeFmt);
                enriched.put("elevFmt", elevFmt);
                enriched.put("hrFmt",   hrFmt);
                enriched.put("barPct",  barPct);
                splits.add(enriched);
            }
        }
        model.addAttribute("splits", splits);

        // Análisis IA
        String sessionKey = "geminiActivity_" + activityId;
        String aiAnalysis = (String) session.getAttribute(sessionKey);
        if (aiAnalysis == null || isBadAiResponse(aiAnalysis)) {
            aiAnalysis = gemini.analyzeActivity(activityId, activity, athleteId);
            if (!isBadAiResponse(aiAnalysis)) {
                session.setAttribute(sessionKey, aiAnalysis);
            }
        }
        model.addAttribute("aiAnalysis", aiAnalysis);

        return "activity";
    }

    // ── Vista calendario día a día ────────────────────────────────

    @GetMapping("/calendar")
    public String calendar(@AuthenticationPrincipal OAuth2User user,
                           @RegisteredOAuth2AuthorizedClient("strava") OAuth2AuthorizedClient client,
                           Model model,
                           HttpSession session) {

        String token = client.getAccessToken().getTokenValue();

        // Perfil básico para header
        JsonNode athlete = fetchJson(token, STRAVA_API + "/athlete");
        String athleteId = athlete.path("id").asText(user.getName());
        String firstName = athlete.path("firstname").asText("");
        String lastName  = athlete.path("lastname").asText("");
        String name = (firstName + " " + lastName).trim();
        if (name.isBlank()) name = athleteId;
        String avatar = athlete.path("profile").asText("");
        if (avatar.contains("avatar/athlete")) avatar = "";
        model.addAttribute("userName", name);
        model.addAttribute("avatarUrl", avatar);

        // Traer las últimas 60 actividades para tener historial suficiente
        JsonNode activitiesRaw = fetchJson(token,
                STRAVA_API + "/athlete/activities?per_page=60&page=1");

        // Agrupar por fecha (yyyy-MM-dd)
        Map<String, List<Map<String, Object>>> byDay = new LinkedHashMap<>();

        for (JsonNode act : activitiesRaw) {
            if (!act.isObject()) continue;
            String dateStr = act.path("start_date_local").asText("");
            String dayKey  = dateStr.length() >= 10 ? dateStr.substring(0, 10) : dateStr;
            if (dayKey.isBlank()) continue;

            double distM  = act.path("distance").asDouble(0);
            double distKm = distM / 1000.0;
            int movSec    = act.path("moving_time").asInt(0);
            double elevM  = act.path("total_elevation_gain").asDouble(0);
            String sport  = act.path("sport_type").asText(act.path("type").asText("Other"));

            Map<String, Object> enriched = new LinkedHashMap<>();
            enriched.put("id",          act.path("id").asText(""));
            enriched.put("name",        act.path("name").asText("Actividad"));
            enriched.put("sport",       sport);
            enriched.put("sportEmoji",  sportEmoji(sport));
            enriched.put("distanceKm",  String.format("%.2f", distKm));
            enriched.put("timeFmt",     formatDuration(movSec));
            enriched.put("elevFmt",     String.format("%.0f m", elevM));
            enriched.put("avgHr",       act.path("average_heartrate").asInt(0) > 0
                    ? act.path("average_heartrate").asText("") : "");
            if (distM > 0 && movSec > 0 && isRunLike(sport)) {
                enriched.put("paceFmt", formatPace((int)(movSec / distKm)));
            } else {
                enriched.put("paceFmt", "");
            }

            byDay.computeIfAbsent(dayKey, k -> new ArrayList<>()).add(enriched);
        }

        // Construir lista de días con totales + análisis IA
        List<Map<String, Object>> days = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> entry : byDay.entrySet()) {
            String dayKey = entry.getKey();
            List<Map<String, Object>> acts = entry.getValue();

            double totalDist = 0; int totalSec = 0; double totalElev = 0;
            for (Map<String, Object> a : acts) {
                totalDist += Double.parseDouble(((String) a.get("distanceKm")).replace(",", "."));
                totalSec  += parseDurationToSec((String) a.get("timeFmt"));
                totalElev += Double.parseDouble(((String) a.get("elevFmt")).replace(" m","").replace(",","."));
            }

            // Análisis IA del día (desde sesión para no llamar cada vez)
            String sessionKey = "geminiDay_" + athleteId + "_" + dayKey;
            String aiAnalysis = (String) session.getAttribute(sessionKey);
            if (aiAnalysis == null || isBadAiResponse(aiAnalysis)) {
                // Construir lista de JsonNode para el prompt
                List<JsonNode> actNodes = new ArrayList<>();
                for (JsonNode act : activitiesRaw) {
                    String d = act.path("start_date_local").asText("");
                    if (d.startsWith(dayKey)) actNodes.add(act);
                }
                aiAnalysis = gemini.analyzeDaySummary(dayKey, actNodes, athleteId);
                if (!isBadAiResponse(aiAnalysis)) {
                    session.setAttribute(sessionKey, aiAnalysis);
                }
            }

            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date",        dayKey);
            day.put("activities",  acts);
            day.put("totalDist",   String.format("%.2f", totalDist));
            day.put("totalTime",   formatDuration(totalSec));
            day.put("totalElev",   String.format("%.0f", totalElev));
            day.put("actCount",    acts.size());
            day.put("aiAnalysis",  aiAnalysis);
            days.add(day);
        }

        model.addAttribute("days", days);
        return "calendar";
    }

    // ── Prompt personalizado para una actividad ───────────────────

    @PostMapping("/activity/{id}/ask")
    @ResponseBody
    public String askActivityPrompt(
            @RegisteredOAuth2AuthorizedClient("strava") OAuth2AuthorizedClient client,
            @PathVariable("id") String activityId,
            @RequestParam("prompt") String userPrompt) {

        String token = client.getAccessToken().getTokenValue();
        String athleteId = fetchJson(token, STRAVA_API + "/athlete").path("id").asText("");
        JsonNode activity = fetchJson(token, STRAVA_API + "/activities/" + activityId);
        return gemini.askCustomPromptActivity(userPrompt, activityId, activity, athleteId);
    }

    // ── Prompt personalizado para un día del calendario ───────────

    @PostMapping("/calendar/ask")
    @ResponseBody
    public String askDayPrompt(
            @RegisteredOAuth2AuthorizedClient("strava") OAuth2AuthorizedClient client,
            @RequestParam("dayKey") String dayKey,
            @RequestParam("prompt") String userPrompt) {

        String token = client.getAccessToken().getTokenValue();
        String athleteId = fetchJson(token, STRAVA_API + "/athlete").path("id").asText("");
        JsonNode activitiesRaw = fetchJson(token,
                STRAVA_API + "/athlete/activities?per_page=60&page=1");

        List<JsonNode> actNodes = new ArrayList<>();
        for (JsonNode act : activitiesRaw) {
            String d = act.path("start_date_local").asText("");
            if (d.startsWith(dayKey)) actNodes.add(act);
        }
        return gemini.askCustomPromptDay(userPrompt, dayKey, actNodes, athleteId);
    }

    // ── Chat libre con Gemini ─────────────────────────────────────

    @GetMapping("/chat")
    public String chat(@AuthenticationPrincipal OAuth2User user,
                       @RegisteredOAuth2AuthorizedClient("strava") OAuth2AuthorizedClient client,
                       Model model) {

        String token = client.getAccessToken().getTokenValue();

        // Perfil básico para el header
        JsonNode athlete = fetchJson(token, STRAVA_API + "/athlete");
        String athleteId = athlete.path("id").asText(user.getName());
        String firstName = athlete.path("firstname").asText("");
        String lastName  = athlete.path("lastname").asText("");
        String name = (firstName + " " + lastName).trim();
        if (name.isBlank()) name = athleteId;
        String avatar = athlete.path("profile").asText("");
        if (avatar.contains("avatar/athlete")) avatar = "";
        model.addAttribute("userName", name);
        model.addAttribute("avatarUrl", avatar);

        return "chat";
    }

    @PostMapping("/chat/ask")
    @ResponseBody
    public String askChat(
            @AuthenticationPrincipal OAuth2User user,
            @RegisteredOAuth2AuthorizedClient("strava") OAuth2AuthorizedClient client,
            @RequestParam("prompt") String userPrompt) {

        String token = client.getAccessToken().getTokenValue();

        JsonNode athlete = fetchJson(token, STRAVA_API + "/athlete");
        String athleteId = athlete.path("id").asText(user.getName());
        String firstName = athlete.path("firstname").asText("");
        String lastName  = athlete.path("lastname").asText("");
        String name = (firstName + " " + lastName).trim();
        if (name.isBlank()) name = athleteId;

        // Estadísticas y actividades recientes
        JsonNode stats = fetchJson(token, STRAVA_API + "/athletes/" + athleteId + "/stats");
        JsonNode activitiesRaw = fetchJson(token, STRAVA_API + "/athlete/activities?per_page=20&page=1");

        // Construir sport breakdown
        Map<String, Long> sportCount = new LinkedHashMap<>();
        for (JsonNode act : activitiesRaw) {
            if (!act.isObject()) continue;
            String sport = act.path("sport_type").asText(act.path("type").asText("Other"));
            sportCount.merge(sport, 1L, Long::sum);
        }
        List<Map<String, Object>> sportBreakdown = sportCount.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .map(e -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("sport", e.getKey());
                    m.put("count", e.getValue());
                    return m;
                }).toList();

        return gemini.askFreeChat(userPrompt, athleteId, name, stats, activitiesRaw, sportBreakdown);
    }

    // ── Helpers ───────────────────────────────────────────────────

    /** Convierte "1h 23m" o "45:10" de vuelta a segundos (solo para totales de día) */
    private int parseDurationToSec(String fmt) {
        if (fmt == null || fmt.isBlank()) return 0;
        try {
            if (fmt.contains("h")) {
                String[] p = fmt.replace("m", "").split("h ");
                return Integer.parseInt(p[0].trim()) * 3600 + Integer.parseInt(p[1].trim()) * 60;
            }
            String[] p = fmt.split(":");
            return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
        } catch (Exception e) { return 0; }
    }

    private JsonNode fetchJson(String token, String url) {
        try {
            ResponseEntity<String> resp = rest.exchange(
                    url, HttpMethod.GET, bearerEntity(token), String.class);
            return mapper.readTree(resp.getBody());
        } catch (Exception e) {
            return mapper.createObjectNode();
        }
    }

    private HttpEntity<Void> bearerEntity(String token) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(token);
        return new HttpEntity<>(h);
    }

    private String formatDuration(int totalSeconds) {
        if (totalSeconds <= 0) return "0:00";
        int hours   = totalSeconds / 3600;
        int minutes = (totalSeconds % 3600) / 60;
        int secs    = totalSeconds % 60;
        if (hours > 0) {
            return hours + "h " + String.format("%02d", minutes) + "m";
        }
        return minutes + ":" + String.format("%02d", secs);
    }

    private String formatPace(int secPerKm) {
        int min = secPerKm / 60;
        int sec = secPerKm % 60;
        return min + ":" + String.format("%02d", sec) + "/km";
    }

    private boolean isRunLike(String sport) {
        if (sport == null) return false;
        String s = sport.toLowerCase();
        return s.contains("run") || s.contains("walk") || s.contains("hike") || s.contains("trail");
    }

    private String sportEmoji(String sport) {
        if (sport == null) return "\uD83C\uDFC3"; // 🏃
        return switch (sport.toLowerCase()) {
            case "run", "virtualrun"         -> "\uD83C\uDFC3"; // 🏃
            case "ride", "virtualride"       -> "\uD83D\uDEB4"; // 🚴
            case "swim"                      -> "\uD83C\uDFCA"; // 🏊
            case "walk"                      -> "\uD83D\uDEB6"; // 🚶
            case "hike"                      -> "\uD83E\uDD7E"; // 🥾
            case "alpineski", "nordicski"    -> "\u26F7";        // ⛷
            case "yoga"                      -> "\uD83E\uDDD8"; // 🧘
            case "workout", "weighttraining" -> "\uD83D\uDCAA"; // 💪
            case "kayaking", "canoeing"      -> "\uD83D\uDEF6"; // 🛶
            case "soccer"                    -> "\u26BD";        // ⚽
            case "tennis"                    -> "\uD83C\uDFBE"; // 🎾
            default                          -> "\uD83C\uDFC5"; // 🏅
        };
    }

    /** Devuelve true si la respuesta de IA es un error, está vacía o fue truncada. */
    private boolean isBadAiResponse(String s) {
        if (s == null || s.isBlank()) return true;
        return s.contains("\u23F3")          // ⏳ límite de API
            || s.contains("\u26A0")          // ⚠ error genérico
            || s.contains("se ve cortada");  // respuesta truncada por MAX_TOKENS
    }
}

