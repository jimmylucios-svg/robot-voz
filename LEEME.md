# 🤖 Robot de Voz para Android

Un asistente que escucha todo el tiempo, incluso con la app cerrada y la pantalla apagada. Dices **"Oye robot"** y luego lo que quieres que haga. El reconocimiento de voz funciona **sin internet**.

---

## Cómo obtener el APK

### Opción A: Android Studio (en tu computadora)

1. Instala **Android Studio**: https://developer.android.com/studio
2. Descomprime esta carpeta y ábrela en Android Studio: **File → Open → RobotVoz**.
3. Espera a que termine de descargar lo necesario ("Gradle sync"). La primera vez tarda unos minutos.
4. Conecta tu teléfono por USB con la **Depuración USB** activada (Ajustes → Acerca del teléfono → toca 7 veces "Número de compilación" → vuelve a Ajustes → Opciones de desarrollador → Depuración USB).
5. Presiona el botón verde **▶ Run**. La app se instala sola.

   Si prefieres el archivo APK: **Build → Build App Bundle(s) / APK(s) → Build APK(s)**. Lo encontrarás en `app/build/outputs/apk/`.

### Opción B: GitHub (sin instalar nada)

1. Crea una cuenta en https://github.com y un repositorio nuevo, por ejemplo `robot-voz`.
2. En el repositorio, toca **"uploading an existing file"** y arrastra **todo el contenido** de esta carpeta, incluida la carpeta oculta `.github`. Si no puedes subir la carpeta `.github` desde el navegador, usa GitHub Desktop.
3. Ve a la pestaña **Actions**. Se compilará solo en unos 5 minutos.
4. Al terminar, abre la compilación y descarga **RobotVoz-apk** (es un .zip con el APK dentro).
5. Pasa el APK a tu teléfono, ábrelo y acepta "Instalar apps de fuentes desconocidas".

---

## Primera configuración (en el teléfono)

Abre **Robot de Voz** y completa los pasos en orden:

1. **Voz en español**: descarga unos 40 MB, una sola vez.
2. **Micrófono y notificaciones**
3. **Contactos, llamadas y SMS**
4. **Control de apps (Accesibilidad)**: muy importante. Sin esto el robot no puede tocar botones, enviar WhatsApp solo ni abrir apps con la pantalla apagada.
   - En Android 13 o superior puede aparecer **"Ajuste restringido"**. Solución: *Info de la app → menú ⋮ (arriba a la derecha) → "Permitir ajustes restringidos"*, y vuelve a activarlo.
5. **Batería sin restricciones**
6. **Mostrar sobre otras apps**
7. **Inicio automático** (Xiaomi, Huawei, Oppo, Vivo, etc.)

Luego toca **Activar robot**. Verás un aviso fijo "Robot de voz activo": eso es lo que lo mantiene funcionando. No lo quites.

---

## Qué le puedes decir

Siempre empieza con **"Oye robot…"**. También puedes decir solo "Oye robot", esperar el **pitido** y decir la orden.

| Para… | Di… |
|---|---|
| Abrir apps | abre WhatsApp · abre la cámara · ve a ajustes |
| Alarma | pon una alarma a las seis y media de la mañana · alarma en veinte minutos |
| Temporizador | temporizador de cinco minutos |
| Linterna | enciende la linterna · apaga la linterna |
| Volumen | sube el volumen · baja el volumen · silencio · volumen al máximo |
| Información | qué hora es · qué día es hoy · cuánta batería tengo |
| Llamar | llama a mamá · llama al nueve ocho siete… |
| WhatsApp | dile a Juan que llego en diez minutos · manda un WhatsApp a Ana diciendo hola |
| SMS | envía un SMS a papá que ya llegué |
| Pantalla | toca enviar · escribe hola · baja · sube · desliza a la izquierda · atrás · inicio · recientes · notificaciones · captura de pantalla · bloquea la pantalla |
| Traducir | traduce al inglés dónde está el baño · cómo se dice gracias en japonés |
| Cuentas | cuánto es doce por tres más cinco · cuánto es el veinte por ciento de trescientos |
| Buscar | busca recetas de ceviche · pon salsa en YouTube |
| Preguntas | cualquier pregunta (quién, qué, cómo…) se abre en Google |
| Otros | ayuda · gracias · apágate |

Antes de **enviar un mensaje**, el robot te lo lee y pregunta si lo envía: responde **"sí"** o **"no"**.

Idiomas para traducir: inglés, francés, portugués, italiano, alemán, japonés, chino, coreano, ruso, árabe, neerlandés, catalán, griego, turco, polaco, sueco, hindi y ucraniano. La primera vez que usas un idioma se descarga (unos 30 MB). Después traduce sin internet.

---

## Consejos y límites

- **Batería**: escuchar todo el tiempo consume algo más de batería de lo normal. Puedes apagarlo con "Oye robot, apágate" o con el botón **Detener** del aviso.
- **Si no te entiende "robot"**: en Preferencias puedes cambiar la palabra (por ejemplo "jarvis", "amigo" o "compu"). Usa una palabra corta y clara.
- **Nombres raros**: el reconocimiento sin internet entiende bien el español común. Los nombres de contactos o apps muy extranjeros pueden no reconocerse. En ese caso, cambia el nombre del contacto a algo fácil de decir (por ejemplo "Jefe").
- **WhatsApp**: si el contacto no tiene el código de país, se usa el que pusiste en Preferencias (51 para Perú).
- **Después de reiniciar** el teléfono, el robot se enciende solo. Si Android no lo deja, verás una notificación "Toca para activar el robot".
- **Comandos fijos**: el robot no usa inteligencia artificial. Entiende las frases de la tabla y sus variantes cercanas. Para agregar comandos, edita `CommandProcessor.kt`.

## Archivos del proyecto

- `RobotService.kt`: servicio que escucha siempre, detecta la palabra clave y habla.
- `CommandProcessor.kt`: entiende las órdenes. Aquí se agregan comandos nuevos.
- `Actions.kt`: acciones del teléfono (apps, alarmas, llamadas, WhatsApp, SMS, traducción).
- `RobotAccessibilityService.kt`: tocar, escribir y deslizar en otras apps.
- `MainActivity.kt`: pantalla de configuración.
- `TextUtil.kt`: números en palabras, comparación de nombres, etc.
