package com.stravastats.app;

import jakarta.persistence.*;

/**
 * Perfil del usuario almacenado en base de datos H2 (fichero local).
 * La clave es el athleteId de Strava (string numérico).
 */
@Entity
@Table(name = "user_profile")
public class UserProfile {

    @Id
    @Column(name = "athlete_id", nullable = false)
    private String athleteId;

    // ── Datos físicos ─────────────────────────────────────────────
    private Double weightKg;
    private Integer heightCm;
    private Integer age;
    private String  gender;   // "M" / "F" / "X"

    // ── Objetivos e instrucciones para Gemini ─────────────────────
    @Column(length = 1000)
    private String mainGoal;          // p.ej. "quiero correr más km sin cansarme"

    @Column(length = 2000)
    private String geminiInstructions; // instrucciones libres para personalizar todas las respuestas

    // ── Contexto adicional ────────────────────────────────────────
    @Column(length = 500)
    private String trainingLevel;   // "principiante" / "intermedio" / "avanzado"

    @Column(length = 500)
    private String injuries;        // lesiones actuales o pasadas relevantes

    @Column(length = 500)
    private String weeklyHours;     // horas de entrenamiento semanales

    // ── Constructores ──────────────────────────────────────────────
    public UserProfile() {}

    public UserProfile(String athleteId) {
        this.athleteId = athleteId;
    }

    // ── Getters y Setters ─────────────────────────────────────────
    public String getAthleteId()           { return athleteId; }
    public void   setAthleteId(String v)   { this.athleteId = v; }

    public Double  getWeightKg()           { return weightKg; }
    public void    setWeightKg(Double v)   { this.weightKg = v; }

    public Integer getHeightCm()           { return heightCm; }
    public void    setHeightCm(Integer v)  { this.heightCm = v; }

    public Integer getAge()                { return age; }
    public void    setAge(Integer v)       { this.age = v; }

    public String  getGender()             { return gender; }
    public void    setGender(String v)     { this.gender = v; }

    public String  getMainGoal()           { return mainGoal; }
    public void    setMainGoal(String v)   { this.mainGoal = v; }

    public String  getGeminiInstructions() { return geminiInstructions; }
    public void    setGeminiInstructions(String v) { this.geminiInstructions = v; }

    public String  getTrainingLevel()      { return trainingLevel; }
    public void    setTrainingLevel(String v) { this.trainingLevel = v; }

    public String  getInjuries()           { return injuries; }
    public void    setInjuries(String v)   { this.injuries = v; }

    public String  getWeeklyHours()        { return weeklyHours; }
    public void    setWeeklyHours(String v){ this.weeklyHours = v; }

    /** Devuelve true si el perfil tiene algún dato útil para Gemini */
    public boolean hasAnyData() {
        return (weightKg != null)
            || (heightCm != null)
            || (age != null)
            || (mainGoal != null && !mainGoal.isBlank())
            || (geminiInstructions != null && !geminiInstructions.isBlank())
            || (trainingLevel != null && !trainingLevel.isBlank())
            || (injuries != null && !injuries.isBlank())
            || (weeklyHours != null && !weeklyHours.isBlank());
    }
}

