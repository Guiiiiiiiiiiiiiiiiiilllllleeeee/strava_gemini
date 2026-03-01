# � Stravastats

Dashboard deportivo que conecta con la **API de Strava** para visualizar tus actividades, estadísticas y progresión, con análisis inteligente generado por **Google Gemini**.

![Java](https://img.shields.io/badge/Java-24-orange?logo=openjdk)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0-green?logo=springboot)
![Gemini](https://img.shields.io/badge/Gemini-2.5--flash-blue?logo=google)

## ✨ Funcionalidades

- **Dashboard principal** — resumen de estadísticas, gráficas de distancia/ritmo, análisis IA del perfil deportivo
- **Detalle de actividad** — métricas completas, splits por km, frecuencia cardíaca, análisis IA individual
- **Calendario** — historial día a día con resumen IA de cada jornada
- **Chat con Gemini** — pregunta cualquier cosa usando tu perfil (peso, edad, altura…) y tus datos de actividades como contexto
- **Perfil personalizado** — configura peso, edad, altura, objetivos, lesiones e instrucciones para Gemini
- **Prompts personalizados** — haz preguntas libres en cada actividad o día del calendario
- Autenticación OAuth2 con Strava
- Caché inteligente de respuestas IA (30 min)
- Base de datos H2 local para persistir el perfil

## 🛠️ Tecnologías

- Java 24 + Spring Boot 4
- Spring Security OAuth2 (Strava)
- Google Gemini API (`gemini-2.5-flash`)
- Strava API v3
- Thymeleaf + Chart.js
- H2 Database (fichero local)

## 📸 Vistas

| Dashboard | Actividad | Chat IA |
|-----------|-----------|---------|
| Estadísticas + gráficas + análisis IA | Splits, FC, desnivel + análisis | Pregunta lo que quieras con contexto completo |

## 🚀 Cómo ejecutar el proyecto

### 1. Clonar el repositorio

```bash
git clone https://github.com/TU_USUARIO/stravastats.git
cd stravastats
```

### 2. Configurar credenciales

Copia el archivo de ejemplo y rellena tus credenciales reales:

```bash
cp src/main/resources/application.yml.example src/main/resources/application.yml
```

Edita `src/main/resources/application.yml` y sustituye:

| Placeholder | Dónde obtenerlo |
|---|---|
| `YOUR_STRAVA_CLIENT_ID` | [Strava API Settings](https://www.strava.com/settings/api) |
| `YOUR_STRAVA_CLIENT_SECRET` | [Strava API Settings](https://www.strava.com/settings/api) |
| `YOUR_GEMINI_API_KEY` | [Google AI Studio](https://aistudio.google.com/app/apikey) |

> ⚠️ En los ajustes de tu API de Strava, añade `http://127.0.0.1:8081/login/oauth2/code/strava` como **Authorization Callback Domain**: `127.0.0.1`.

### 3. Ejecutar

```bash
./mvnw spring-boot:run
```

Abre el navegador en [http://127.0.0.1:8081](http://127.0.0.1:8081)

## 📁 Estructura del proyecto

```
src/main/
├── java/com/stravastats/app/
│   ├── StravastatsApplication.java   # Punto de entrada
│   ├── StravaController.java        # Controlador principal (dashboard, actividad, calendario, chat)
│   ├── GeminiService.java           # Integración con Gemini AI
│   ├── UserProfile.java             # Entidad JPA (perfil del atleta)
│   ├── UserProfileController.java   # CRUD del perfil personal
│   ├── UserProfileRepository.java   # Repositorio JPA
│   └── SecurityConfig.java          # Configuración OAuth2
└── resources/
    ├── application.yml.example       # Plantilla de configuración (copiar a application.yml)
    └── templates/
        ├── dashboard.html            # Dashboard principal
        ├── activity.html             # Detalle de actividad
        ├── calendar.html             # Calendario día a día
        ├── chat.html                 # Chat libre con Gemini
        └── profile.html              # Perfil del atleta
```

## 🔑 Notas

- El modelo de IA usado es **Gemini 2.5 Flash** (compatible con cuentas gratuitas).
- Las respuestas de IA se cachean 30 minutos por usuario para no superar los límites de la API.
- Si ves el error *429 TOO_MANY_REQUESTS*, espera unos minutos o usa una API key con cuota disponible.
- El perfil del usuario (peso, edad, etc.) se guarda en una base de datos H2 local en `data/`.
- `application.yml` está en `.gitignore` — **nunca se subirán credenciales** al repo.

## 📄 Licencia

MIT
