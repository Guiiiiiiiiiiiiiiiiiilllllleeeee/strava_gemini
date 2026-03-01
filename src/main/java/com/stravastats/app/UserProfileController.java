package com.stravastats.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import jakarta.servlet.http.HttpSession;

@Controller
@RequestMapping("/profile")
public class UserProfileController {

    private final UserProfileRepository repo;
    private final RestTemplate rest = new RestTemplate();
    private final ObjectMapper mapper = new ObjectMapper();
    private static final String STRAVA_API = "https://www.strava.com/api/v3";

    public UserProfileController(UserProfileRepository repo) {
        this.repo = repo;
    }

    @GetMapping
    public String showProfile(
            @AuthenticationPrincipal OAuth2User user,
            @RegisteredOAuth2AuthorizedClient("strava") OAuth2AuthorizedClient client,
            Model model,
            HttpSession session) {

        String token     = client.getAccessToken().getTokenValue();
        JsonNode athlete = fetchJson(token, STRAVA_API + "/athlete");
        String athleteId = athlete.path("id").asText(user.getName());

        // Datos básicos del header
        String firstName = athlete.path("firstname").asText("");
        String lastName  = athlete.path("lastname").asText("");
        String name = (firstName + " " + lastName).trim();
        if (name.isBlank()) name = athleteId;
        String avatar = athlete.path("profile").asText("");
        if (avatar.contains("avatar/athlete")) avatar = "";
        model.addAttribute("userName", name);
        model.addAttribute("avatarUrl", avatar);

        // Cargar o crear perfil
        UserProfile profile = repo.findById(athleteId)
                .orElseGet(() -> {
                    UserProfile p = new UserProfile(athleteId);
                    // Pre-rellenar con datos de Strava si están disponibles
                    double w = athlete.path("weight").asDouble(0);
                    if (w > 0) p.setWeightKg(w);
                    int stravaAge = inferAge(athlete.path("created_at").asText(""));
                    // Strava no expone edad directamente; dejamos en blanco
                    return p;
                });

        model.addAttribute("profile", profile);
        // Mensaje flash tras guardar
        return "profile";
    }

    @PostMapping
    public String saveProfile(
            @AuthenticationPrincipal OAuth2User user,
            @RegisteredOAuth2AuthorizedClient("strava") OAuth2AuthorizedClient client,
            @RequestParam(required = false) String weightKg,
            @RequestParam(required = false) String heightCm,
            @RequestParam(required = false) String age,
            @RequestParam(required = false) String gender,
            @RequestParam(required = false) String trainingLevel,
            @RequestParam(required = false) String weeklyHours,
            @RequestParam(required = false) String injuries,
            @RequestParam(required = false) String mainGoal,
            @RequestParam(required = false) String geminiInstructions,
            RedirectAttributes redirect,
            HttpSession session) {

        String token     = client.getAccessToken().getTokenValue();
        JsonNode athlete = fetchJson(token, STRAVA_API + "/athlete");
        String athleteId = athlete.path("id").asText(user.getName());

        UserProfile profile = repo.findById(athleteId)
                .orElseGet(() -> new UserProfile(athleteId));

        // Actualizar campos
        profile.setWeightKg(parseDouble(weightKg));
        profile.setHeightCm(parseInteger(heightCm));
        profile.setAge(parseInteger(age));
        profile.setGender(blank(gender) ? null : gender.trim());
        profile.setTrainingLevel(blank(trainingLevel) ? null : trainingLevel.trim());
        profile.setWeeklyHours(blank(weeklyHours) ? null : weeklyHours.trim());
        profile.setInjuries(blank(injuries) ? null : injuries.trim());
        profile.setMainGoal(blank(mainGoal) ? null : mainGoal.trim());
        profile.setGeminiInstructions(blank(geminiInstructions) ? null : geminiInstructions.trim());

        repo.save(profile);

        // Invalidar caché de IA para que se regenere con el nuevo perfil
        session.removeAttribute("geminiAnalysis_" + athleteId);

        redirect.addFlashAttribute("saved", true);
        return "redirect:/profile";
    }

    // ── Helpers ───────────────────────────────────────────────────

    private JsonNode fetchJson(String token, String url) {
        try {
            HttpHeaders h = new HttpHeaders();
            h.setBearerAuth(token);
            ResponseEntity<String> resp = rest.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(h), String.class);
            return mapper.readTree(resp.getBody());
        } catch (Exception e) {
            return mapper.createObjectNode();
        }
    }

    private Double  parseDouble(String s)  { try { return (s == null || s.isBlank()) ? null : Double.parseDouble(s.trim().replace(",",".")); } catch (Exception e) { return null; } }
    private Integer parseInteger(String s) { try { return (s == null || s.isBlank()) ? null : Integer.parseInt(s.trim()); } catch (Exception e) { return null; } }
    private boolean blank(String s) { return s == null || s.isBlank(); }

    /** Strava no expone la edad, devolvemos 0 para que el campo quede vacío */
    private int inferAge(String createdAt) { return 0; }
}

