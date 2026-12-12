# Plan de mejoras de Android por actualizaciones

Fecha: 27 de octubre de 2026. Estado: en ejecución; las casillas de cada entrega indican lo implementado y comprobado.

El objetivo es mejorar la confianza al conducir: indicaciones que se detienen cuando corresponde, mapas que explican y recuperan sus fallos, viajes que se pueden continuar y reportes que llegan correctamente. Se aprovechan la navegación, las voces locales, el offline y los reportes que ya existen.

La [auditoría técnica](AUDITORIA-ANDROID-2026-10.md) contiene la evidencia, archivos y límites del análisis. Este documento sirve para tomar la siguiente tarea, implementarla, comprobarla y publicar una actualización pequeña.

## Por dónde empezar

1. Preparar una compilación release de referencia y el circuito de actualización de **P0**.
2. Trabajar primero en **E01: detener la voz pendiente**. Reproducir con un reloj y un motor de voz de prueba; corregir y publicar cuando pase la aceptación.
3. Continuar con **E02: confirmar reportes correctamente**, **E03: región offline realmente lista** y **E04: reportar con GPS válido**. Cada una puede generar su propio APK.
4. Medir con la misma ruta y los mismos teléfonos antes de prometer mejoras de velocidad. Las optimizaciones de **E15** se eligen a partir de esos resultados.

No hace falta terminar una fase completa para lanzar. Una entrega es una unidad publicable; sus casillas son pasos de esa misma entrega. Si una ficha indica dos publicaciones, terminar y validar la primera antes de ampliar el alcance.

## Orden de trabajo

Las jornadas son estimaciones iniciales por persona, incluyendo pruebas específicas del cambio. No son fechas comprometidas ni suman un calendario: faltan asignación de equipo, reproducción y disponibilidad de dispositivos. El orden agrupa complejidad creciente; dentro de cada grupo se prioriza confianza y estabilidad.

| Entrega | Qué recibe el usuario | Dificultad | Jornadas orientativas | Dependencia funcional |
| --- | --- | --- | --- | --- |
| E01 | La voz se detiene al silenciar, terminar o recibir una llamada | Fácil | 1–2 | Ninguna |
| E02 | Confirmaciones de reportes y reintentos fiables | Fácil | 1–2 | Ninguna |
| E03 | Descargas offline que dicen exactamente qué quedó listo | Fácil | 1–2 | Ninguna |
| E04 | Reportes con ubicación válida | Fácil | 1–2 | Ninguna |
| E05 | Micrófono recuperable después de errores | Baja a media | 2–4 | Ninguna |
| E06 | Android Auto aprovecha rumbo y precisión del GPS | Baja a media | 2–4 | Ninguna |
| E07 | Descargas largas se detienen de forma controlada | Baja a media | 2–4 | Ninguna |
| E08 | Capas que cargan sin bloquear la interfaz y recuperan fallos | Baja a media | 2–4 por publicación | Ninguna |
| E09 | Pantalla de conducción más clara, también sin destino | Media | 3–5 | E03 y E08 para estados fiables del mapa |
| E10 | Reanudar conserva preferencias y permite reintentar | Media | 3–5 | Ninguna |
| E11 | Reanudar conserva todas las paradas pendientes | Media | 3–5 | E10 |
| E12 | Indicaciones en español mejor comprobadas | Media | 3–5 | E01 |
| E13 | Reportes que se recuperan y ordenan al volver la red | Media | 3–5 por publicación | E02 |
| E14 | Avisos continuos en PiP, pantalla bloqueada y Android Auto | Media a alta | 4–8 por publicación | E01, E06 y E13 |
| E15 | Arranque y conducción más fluidos, con mediciones | Media a alta | 4–8 por optimización | Línea base de P0; E08 |
| E16 | Avisos de incidentes más pertinentes para la vía | Media a alta | 4–8 por publicación | E02 y E13 |
| E17 | Navegación que distingue GPS real de posición estimada | Media a alta | 4–8 | E06 |
| E18 | Preparar el mapa del trayecto y cruzar regiones offline | Alta | 5–10 por publicación | E03, E08 y E15 |
| E19 | Guardar reportes durante cortes breves de conexión | Alta | 5–10 por lado, API y Android | E02, E04, E13; contrato desplegado |
| E20 | Reportar y responder por voz | Alta en el flujo completo | 2–4 comandos locales; 5–10 reportes | Local: E01/E05; reportes: añadir E02/E04; Auto: añadir E14 |

Todas las publicaciones comparten los controles de P0 y la [validación mínima](#validación-de-cada-actualización). «Ninguna» significa que la corrección no depende de otra funcionalidad nueva. Los trabajos posteriores F01–F07 amplían estabilidad e integración sin bloquear estas primeras correcciones.

## P0. Preparar la referencia y la distribución

Esta preparación puede avanzar en paralelo con E01–E04. No es una reescritura ni una fase larga de arquitectura.

- [ ] Registrar versión base, dispositivo, versión Android, región/recorrido de prueba y configuración de voz/capas. Guardar resultados locales sin ubicaciones personales.
- [ ] Confirmar cuál repositorio publica Android. La CI raíz compila y prueba; los workflows anidados describen otro circuito. Documentar el flujo real y evitar dos generadores de versiones independientes.
- [ ] Configurar un trabajo de publicación que exija firma de producción y versión creciente, compatible con `SelfUpdater`, F-Droid y los APK por arquitectura. Mantener el fallback debug exclusivamente para desarrollo.
- [ ] Promover el mismo APK probado. Instalar encima de la versión anterior y comprobar favoritos, ajustes, regiones, voz y viaje recuperable; no desinstalar para hacer pasar la actualización.

Criterio mínimo de salida: un APK firmado se actualiza sobre la referencia sin pérdida de datos, se conserva su versión y hash en la evidencia y existe una ruta clara para publicar una corrección posterior. Si aparece una regresión, detener la promoción y publicar una versión correctiva con número mayor; no depender de un downgrade que Android pueda rechazar.

Mejoras adicionales del circuito que pueden entregarse por separado, sin retrasar una corrección validada:

- [ ] Añadir verificación de hashes a las dependencias binarias descargadas por `fetch-build-deps.sh`, con fallo explícito y descarga temporal antes de sustituir un archivo válido.
- [ ] Incorporar a la CI efectiva los controles pertinentes ya existentes: pruebas `app/core`, traducciones, análisis estático y smoke en emulador. Añadir pruebas de cada corrección cuando se implemente.

## Entregas pequeñas

### E01. Cancelar toda voz pendiente

Resultado publicable: «La navegación respeta inmediatamente silencio, fin de viaje y llamadas».

- [X] En `VoiceGuide`, invalidar mediante un identificador de generación las órdenes diferidas al detener, cambiar motor, cerrar o perder foco.
- [X] Respetar foco denegado y limitar la cola a instrucciones todavía vigentes; conservar el descenso de volumen de música ya implementado.
- [X] Probar con reloj y sintetizador falsos, y después con TTS/neural y Bluetooth en teléfono.

Aceptación: silenciar o terminar 100 ms después de solicitar una frase impide que empiece más tarde; una llamada hace lo mismo; iniciar otra ruta no reproduce frases anteriores; la música recupera su estado. Evidencia: auditoría **H01**.

Verificado en Huawei MIA-LX9 (Android 12): **337 pruebas JVM correctas** (3 sondas externas omitidas), **24 pruebas automáticas en teléfono y una llamada real por WhatsApp correctas**, TTS eSpeak/Piper en español por Bluetooth y compilación release con R8 correcta. [Evidencia H01](qa/h01-huawei-2026-11-28/README.md).

### E02. Mostrar el resultado real de reportar, votar y retirar

Resultado publicable: «Los reportes muestran si se enviaron y permiten reintentar si falla la conexión».

- [X] En `CommunityReports` y `CommunityUi`, distinguir enviando, confirmado y error; desactivar solo la operación que ya está en curso.
- [X] Agradecer y marcar respondido tras la confirmación HTTP. Conservar el token de retirada si falla el intento.
- [X] Diferenciar conexión fallida, límite 429, reporte vencido 404 y rechazo 403, con mensajes breves y acciones apropiadas.

Aceptación: doble toque genera una operación; fallo de red no aparenta éxito; voto y retirada se pueden reintentar cuando corresponde; la maniobra sigue visible durante el envío. API falsa con respuestas lentas, error y éxito. Solo Android; no requiere backend nuevo. Evidencia: **H15**.

Verificado en Huawei MIA-LX9 (Android 12): **11/11 pruebas de integración correctas**, API falsa sobre HTTP real y compilación release correcta. [Evidencia H15 y capturas](qa/h15-huawei-2026-10-30/README.md).

### E03. Decir cuándo una región offline está realmente lista

Resultado publicable: «Las descargas indican qué falta y permiten completar la región».

- [X] Cambiar el resultado de `fetchRegionArchives()` para distinguir error, cancelación, no publicado e instalado/descargado.
- [X] Revisar el agregado de routing, mapa, lugares y glifos en `downloadRoutingGraph()`; separar componentes indispensables y opcionales.
- [X] Reintentar componentes faltantes sin descargar de nuevo los que ya están verificados.

Aceptación: catálogo inaccesible nunca produce «región lista»; región sin mapas publicados lo explica; desconectar la red tras completar una región deja disponibles las capacidades que la UI promete. Probar catálogo falso, descarga parcial, cancelación y modo avión. Evidencia: **H08** y **H12**.

Verificado en Huawei MIA-LX9 (Android 12): **20/20 pruebas de integración correctas en dos ejecuciones**, catálogo HTTP falso, reintentos sin repetir archivos válidos y modo avión real con mapa dibujado, búsqueda local y ruta calculada. **52 pruebas JVM correctas** (5 sondas externas omitidas) y compilación release con R8/lint correcta. [Evidencia H08/H12, capturas y hashes](qa/h08-h12-huawei-2026-11-28/README.md).

### E04. Capturar una ubicación válida al crear un reporte

Resultado publicable: «Reportar espera una ubicación utilizable y conserva el lugar observado».

- [ ] Usar edad y precisión del fix en `ReportPicker`, con umbrales explícitos y comprobados con trazas.
- [ ] Si aún no hay posición válida, mostrar espera e incorporar la primera válida sin cerrar el selector.
- [ ] Congelar esa posición una vez aceptada y permitir cancelar; no mover el reporte al lugar alcanzado después de elegir su tipo.

Aceptación: GPS nulo, antiguo o impreciso no se envía silenciosamente; recuperar GPS habilita el flujo; un coche detenido en congestión puede reportar con posición válida; moverse durante la elección no desplaza el incidente. Evidencia: **H16**.

## Entregas de complejidad intermedia

### E05. Recuperar el micrófono ante errores y cancelación

Resultado publicable: «La búsqueda por voz se recupera sin reiniciar la aplicación».

- [ ] Añadir reloj monotónico, cancelación cooperativa y tratamiento de lecturas negativas/cero en `AsrRecognizer.listenInner()`.
- [ ] Liberar grabador, stream y foco en todos los caminos; distinguir silencio, permiso faltante y error del motor.
- [ ] Probar pérdida de foco, micrófono ocupado, revocación de permiso, cierre del diálogo y fallo de decodificación.

Aceptación: cada intento termina dentro del límite definido, libera el micrófono y permite volver a escuchar; una lectura fallida no crea un bucle ocupado. Mantener los motores locales y la selección de idioma existentes. Evidencia: **H02**.

### E06. Usar las mismas reglas GPS en teléfono y Android Auto

Resultado publicable: «La navegación en Android Auto tiene la misma información de dirección y precisión que el teléfono».

- [ ] Extraer un adaptador pequeño de fix aceptado que comparta las reglas de fiabilidad actuales.
- [ ] Pasar precisión y rumbo válidos desde `AstianCarSession` a `NavSession`, sin inventar rumbo a partir de una posición detenida.
- [ ] Comparar la misma traza de vía paralela, giro equivocado y detención en ambas entradas.

Aceptación: las decisiones de desvío y recálculo coinciden; un rumbo obsoleto se descarta; conectar Auto conserva el viaje. Reutilizar pruebas de `FixRules`, `Stillness`, proyección con rumbo y giro equivocado. Evidencia: **H04**.

### E07. Detener limpiamente las descargas cuando Android lo exige

Resultado publicable: «Una descarga larga interrumpida por el sistema queda en un estado recuperable».

- [ ] Implementar `onTimeout()` en `DownloadService` para sistemas compatibles y detener el servicio a tiempo.
- [ ] Vincular cada trabajo a una cancelación y dejar intactos los archivos completos; informar descarga pausada/incompleta, según el mecanismo disponible.
- [ ] Probar un límite de servicio reducido en un dispositivo/emulador de prueba; comprobar reanudación o reintento por componente.

Aceptación: el vencimiento no termina en excepción del servicio, no mantiene trabajos sin control y permite continuar desde la UI. Esta primera entrega no promete restaurar automáticamente todas las descargas tras matar el proceso; esa ampliación requiere persistir su cola. Evidencia: **H21**.

### E08. Cargar capas sin red en la interfaz y recuperar fallos

Primera publicación: «Los controles responden aunque falle la carga de una capa».

- [ ] Separar preparación de cabeceras en IO de lectura de `TileSet` ya preparado, exclusivamente en memoria.
- [ ] Representar carga/error y reintentar fuera de Main; cancelar solicitudes que ya no corresponden al estilo activo.

Aceptación de la primera: una cabecera lenta, fallida o cancelada no inicia HTTP en Main; cambiar capa/tema conserva una UI operativa.

Segunda publicación: «Las capas se recuperan al volver la conexión».

- [ ] Diferenciar tesela ausente, error temporal y archivo inválido en `PmtilesReader`/`StreamedPmtiles`.
- [ ] Aplicar reintentos limitados, con espera y cancelación al abandonar la zona.

Aceptación de la segunda: timeout/503 seguido de éxito recupera la capa sin reiniciar; ausencia real no reintenta indefinidamente; datos inválidos no se presentan como capa vacía correcta. No modificar el formato de los archivos descargados. Evidencia: **H09–H10**.

### E09. Mejorar legibilidad y carga visual al conducir

Resultado publicable: «La conducción mantiene visible lo importante y explica la disponibilidad del mapa».

- [ ] Compartir la política de detalle entre navegación en coche y conducción libre: reducir POI/números secundarios al moverse y restaurarlos al detenerse o explorar.
- [ ] Priorizar maniobra y carriles, luego alerta breve y ETA; conservar controles claros de recentrar, voz y reportar. Evitar que los paneles cubran la flecha o el siguiente giro.
- [ ] Añadir un estado discreto de carga/cobertura del mapa separado del GPS, alimentado por resultados reales de E03/E08.
- [ ] Revisar español, modo día/noche, horizontal, pantalla pequeña, texto grande y etiquetas de accesibilidad.

Aceptación: giro, ruta y posición quedan visibles con un aviso comunitario; no hay saltos de encuadre al abrir/cerrar paneles; en modo avión se distingue mapa descargado de falta de cobertura. Registrar capturas comparables y pruebas de `NavFraming`/`BottomOverlay`. No cambiar constantes de suavizado en esta entrega. Evidencia: **H11–H12**.

### E10. Reintentar la recuperación de un viaje sin perder preferencias

Resultado publicable: «Reanudar respeta las evitaciones y no pierde el viaje si falla la conexión».

- [ ] Pasar explícitamente las preferencias aplicables a `directions()` en `resumeNav()`.
- [ ] Conservar el destino si falla GPS o cálculo y mostrar reintento; borrar solo al terminar, descartar o vencer la política de recuperación.
- [ ] Mantener la espera de posición actual que ya existe y evitar solicitudes duplicadas por pulsaciones repetidas.

Aceptación: evitar peajes/autopistas/ferris se respeta al reabrir; un fallo transitorio conserva el viaje; recuperar red permite continuar. Esta entrega todavía conserva el formato antiguo de destino único. Evidencia: **H03**.

### E11. Conservar las paradas pendientes al recuperar el viaje

Resultado publicable: «La aplicación recuerda las paradas que faltan después de cerrarse».

- [ ] Crear un registro versionado con destino, paradas pendientes en orden, modo y opciones necesarias; migrar los registros antiguos.
- [ ] Actualizarlo al pasar/editar paradas y al cambiar de ruta, con escritura atómica.
- [ ] Recalcular desde posición actual al recuperar; mantener consistentes datos del teléfono y Android Auto.

Aceptación: terminar el proceso después de la primera parada de tres conserva las otras dos; no vuelve a incluir la ya visitada; datos incompletos no bloquean el arranque; descartar elimina el registro. Reutilizar `StopsPassedTest`, `NextStopFiguresTest` y `RouteStopsTest`. Evidencia: **H03**.

### E12. Afinar pronunciación y experiencia de voz en español

Resultado publicable: «Indicaciones más claras para calles, números y unidades en español».

- [ ] Crear un corpus sintético de direcciones y maniobras en español, con abreviaturas como Av., Cl., Cra. y Dg.; no usar ubicaciones personales.
- [ ] Escuchar TTS/neural en altavoz y Bluetooth. Normalizar solo el texto hablado cuando la prueba muestre un problema; conservar el rótulo visual original.
- [ ] Hacer comprensible la voz activa y su disponibilidad, con muestra de audio y recuperación si falta el paquete, aprovechando ajustes existentes.

Aceptación: el corpus no pierde números ni unidades, las abreviaturas se interpretan en contexto y no se alteran nombres por sustituciones indiscriminadas; se conservan español e inglés al cambiar idioma/motor. Comparar latencia y comprensión antes/después. No se declara una voz mala sin escucharla. Evidencia: **H06**.

### E13. Recuperar y ordenar los reportes después de una desconexión

Primera publicación: «Los reportes se actualizan al recuperar Internet».

- [ ] Separar último intento de última descarga correcta; refrescar al reconectar SSE.
- [ ] Mostrar datos desactualizados, conservar caducidad y usar espera creciente con variación entre reintentos.

Aceptación de la primera: un incidente retirado durante el corte desaparece al reconectar; no se realizan intentos sin pausa; desactivar comunidad detiene recepción y refrescos.

Segunda publicación: «Una respuesta atrasada ya no pisa un reporte más reciente».

- [ ] Conservar `updatedAt` y `serverTime` ya enviados por la API; fusionar cambios y retiradas con orden explícito.
- [ ] Aislar filas malformadas y descartar resultados de una sesión o zona que ya no sigue activa.

Aceptación de la segunda: reordenar GET/SSE no revive un reporte retirado ni borra una confirmación más nueva; una fila corrupta no elimina las válidas; un GET pendiente no repuebla datos tras desactivar comunidad. El orden de retiradas necesita una política comprobada, no solo comparar fechas de altas. Evidencia: **H17**.

## Entregas de mayor complejidad

### E14. Mantener los avisos durante toda la sesión de conducción

Primera publicación: continuidad en el teléfono. Segunda: Android Auto usa el mismo estado.

- [ ] Sacar recepción y evaluación comunitaria de los composables y darles un propietario ligado a la sesión; dejar a la UI la presentación.
- [ ] Mantener un único flujo de ubicación/avisos para la sesión, con deduplicación al alternar pantalla completa, PiP y coche.
- [ ] Coordinar audio: una maniobra inmediata tiene prioridad; una alerta secundaria caducada se descarta en vez de hablar tarde.

Aceptación por publicación: un aviso se oye una sola vez al cambiar de superficie; sigue funcionando con teléfono bloqueado durante navegación; al finalizar se cierran suscripciones y trabajos; no aumenta el número de conexiones al conectar Auto. Medir consumo durante un recorrido fijo. Conservar exploración normal sin recepción permanente innecesaria. Evidencia: **H04**, **H18**.

### E15. Mejorar rapidez con una referencia reproducible

Primera publicación: una optimización concreta identificada por mediciones, acompañada del escenario que la vigila. Los perfiles y escenarios adicionales se pueden publicar con las optimizaciones posteriores.

- [ ] Crear un recorrido offline determinista para arranque, navegación, voz y alerta, aprovechando replay y el módulo `baselineprofile`.
- [ ] Separar tiempos de primera carretera visible, nombres visibles, ruta lista y primera instrucción; medir el render GL además de Compose.
- [ ] Localizar el mayor coste y corregir uno por actualización: inicialización innecesaria, reconstrucciones de estilo, filtros repetidos, asignaciones o trabajo concurrente.
- [ ] Ampliar el perfil de compilación con el escenario estable de conducción y comparar instalación nueva y actualizada.

Aceptación: mejora repetible superior al ruido de medición, sin regresión sostenida de memoria, red, temperatura o voz. Comparar al menos tres recorridos por build y repetir si los resultados se solapan. No publicar un porcentaje de mejora basado en una sola prueba ni usar un build debug para juzgar fluidez. Evidencia: **H14** y **H22**.

### E16. Avisar sobre el incidente adecuado, a tiempo

Primera publicación: geometría y alertas recibidas muy cerca. Segunda: relevancia según ruta.

- [ ] Proyectar sobre segmentos del incidente, en lugar de elegir únicamente el vértice más próximo.
- [ ] Anunciar una alerta que entra directamente en el estado cercano `Ask`, sin duplicar avisos ya hablados.
- [ ] Usar corredor/progreso del recorrido para descartar incidencias fuera de ruta; en conducción sin destino conservar un filtro prudente por rumbo y distancia.

Aceptación por publicación: fixtures de tramo largo, curva, vía paralela, sentido contrario, incidente tardío y recálculo dan avisos coherentes; cada incidente se anuncia una vez; una maniobra urgente conserva prioridad. No afirmar distinción entre vías superpuestas si el dato no permite identificar la carretera. Evidencia: **H19**.

### E17. Mostrar y limitar la posición estimada cuando se pierde GPS

Resultado publicable: «En túneles se informa la incertidumbre y se evita confirmar eventos sin GPS».

- [ ] Introducir origen del fix, edad y precisión: medido, estimado y replay; compartirlo entre teléfono y Auto.
- [ ] Definir qué decisiones admiten estimación y cuáles necesitan posición real: parada, llegada, desvío y recuperación.
- [ ] Mantener los límites existentes de distancia/velocidad y detención antes del giro; mostrar estado discreto de posición estimada.

Aceptación: perder GPS antes de giro, parada o destino no confirma eventos solo por estimación; recuperarlo restablece seguimiento sin salto injustificado. Validar con trazas de precisión variable. `MockDrive.java` fija 5 m actualmente y necesita ampliarse para representar esos casos. Evidencia: **H05**.

### E18. Preparar los mapas del trayecto

Primera publicación: comprobación previa y descarga de faltantes.

- [x] Calcular cobertura del recorrido para mapa vial, routing y glifos; ofrecer completar paquetes antes de salir.
- [x] Mostrar componentes y espacio necesario, diferenciando cobertura total de parcial. Mantener disponible un viaje online si la persona decide continuar.

Aceptación de la primera: un trayecto marcado como preparado puede dibujarse y navegarse en modo avión con sus componentes necesarios; una región ausente se identifica antes del viaje.

Verificación en el Pixel 6 con API 34. Las pruebas `e18*` de `RegionDownloadDeviceTest` comprueban los tramos intermedios, la descarga selectiva y la opción de continuar con conexión. Con el servidor cerrado y el modo avión activo, calculan una ruta de conducción con el OBF de Mónaco y dibujan el mapa local con MapLibre y el renderizador que usa Android Auto. En Auto, la descarga usa una acción reservada para el vehículo estacionado. Las pantallas instrumentadas se habilitan con `-PplayStore=false`. La prueba de Auto usa un host simulado.

Segunda publicación: continuidad y anticipación acotada.

- [x] Mantener una fuente estable al cruzar archivos regionales y preservar ruta/flecha durante la transición.
- [x] Precargar un corredor por delante con presupuesto explícito de bytes, RAM, concurrencia y política de datos; priorizar siempre el mapa visible.
- [x] Cancelar trabajo del trayecto anterior al recalcular y conservar los mecanismos locales existentes.

Aceptación de la segunda: cruzar dos regiones descargadas en modo avión no vacía el mapa ni reconstruye estilos repetidamente; no se supera el presupuesto; recalcular detiene solicitudes obsoletas. No descargar automáticamente un recorrido completo ilimitado. Evidencia: **H13**.

El corredor avanza en bloques de 1 km y prepara hasta 16 teselas dentro de la ventana de 2 a 12 km por delante del bloque, en los niveles de zoom 13 y 14. Por viaje, limita las lecturas anticipadas locales a 4 MiB y reserva hasta 4 MiB de carga útil para la red, con un máximo de 128 KiB por solicitud y 2 MiB de caché de teselas en RAM. Una sola operación de precarga puede estar en curso. El mapa visible tiene prioridad y la red se usa únicamente con una conexión validada y no medida. Recalcular cancela las solicitudes anteriores y conserva el presupuesto ya consumido.

Verificación H13 en el Pixel 6 con API 34. La prueba cruza de oeste a este y de vuelta en modo avión con dos PMTiles de la red vial de Mónaco. Comprueba carreteras de ambos archivos en el límite, ruta y flecha visibles en el teléfono, y un único estilo durante el cruce. El mapa que usa Android Auto también dibuja carreteras de cada archivo con el mismo renderizador. `DrivePrefetchDeviceTest` comprueba el límite de bytes, el tamaño de la caché, la prioridad de la vista y la cancelación de una solicitud todavía activa cuando empieza un recálculo. Pasaron las 28 pruebas instrumentadas de paquetes regionales, precarga y modo diurno y nocturno de Android Auto con host simulado.

### E19. Guardar reportes durante cortes breves de conexión

Primera publicación: contrato/API compatible. Segunda: cola limitada en Android.

- [ ] Añadir identificador idempotente y hora de observación al contrato, conservando clientes antiguos. Definir caducidad por tipo y qué respuesta recupera un reintento.
- [ ] Desplegar y comprobar el backend antes de habilitar envíos diferidos en Android.
- [ ] Persistir operaciones pendientes, posición observada y estado; permitir cancelación y explicar «pendiente de envío».
- [ ] Expirar novedades que dejaron de ser útiles; borrar el pendiente tras confirmación y mantener los datos mínimos durante el plazo necesario.

Aceptación: respuesta perdida más reintento no duplica el reporte ni añade confirmaciones artificiales; reiniciar mantiene la cola; cancelar impide un envío posterior; un incidente caducado nunca reaparece como reciente. Probar cambio de día de la clave temporal de reportante y recuperación del token de retirada sin alargar innecesariamente la identidad del usuario. Evidencia: **H20**.

### E20. Reportar por voz y responder sin buscar botones

Primera publicación: comandos de navegación locales, adelantable después de E01 y E05. Segunda: crear/confirmar incidentes, añadiendo E02 y E04 como dependencias. Android Auto puede incorporarlos en una tercera publicación después de E14. Los comandos locales no necesitan esperar el flujo comunitario completo.

- [ ] Ampliar `QueryIntent` con «repite la indicación» y «silencia la voz»; conservar el comando ETA existente.
- [ ] Añadir un conjunto pequeño de reportes y respuestas: accidente, peligro, bache, «sigue ahí», «ya no está» y «cancelar», con parser y estados compartidos.
- [ ] Capturar ubicación válida al iniciar; confirmar brevemente el tipo antes de publicar. Solo asociar una respuesta a un incidente activo inequívoco.
- [ ] Hacer que una maniobra urgente interrumpa el diálogo y que el reconocimiento incierto no publique nada.

Aceptación: corpus en español con negaciones, ruido y frases de búsqueda no genera reportes accidentales; cancelar evita el envío; el resultado hablado coincide con la confirmación de E02; silenciar la guía y cancelar una captura tienen comportamientos definidos. E19 es opcional: sin esa entrega, un fallo de conexión debe informarse y permitir reintento manual. Evidencia: **H06**, **H15–H16**.

## Trabajos posteriores del resto del proyecto

Son mejoras separadas, para priorizar cuando las primeras correcciones ya tengan evidencia. Cada fila puede convertirse en una o varias actualizaciones; no deben acumularse dentro de una sola reescritura.

| Trabajo | Primer cambio publicable | Dependencias y aceptación |
| --- | --- | --- |
| F01. Acotar recálculos bloqueados | Registrar intentos activos y limitar trabajo de proveedores no cancelables | Proveedor falso que no responde, 20 intentos y cambio de viaje: tareas acotadas, UI operativa y ninguna respuesta antigua adoptada. Conservar presupuesto/fallback actuales. H07. |
| F02. Reducir archivos grandes | Extraer controlador de cámara sin modificar su comportamiento; después búsqueda, como otra entrega | E15 como referencia. Mismos encuadres y decisiones en fixtures, debug/release compilan y no hay `VerifyError` en arranque. No añadir más lógica a `MapScreen`. H22. |
| F03. Integrar rutas/búsqueda Astian | Un adaptador de `MapDataSource` contra el gateway, activable y con errores controlados | Confirmar primero capacidades y disponibilidad del servicio; prueba de contrato, caída y retorno, manteniendo offline. Fuentes, privacidad y distribución se alinean con el plan maestro, sin asumir endpoints productivos listos. |
| F04. Calidad comunitaria con varias réplicas | Evitar unir reportes de vías paralelas; después compartir límites/eventos entre réplicas | Requiere API/datos viales. Misma vía se agrupa; vías distintas no; cambiar réplica no evita límites ni pierde eventos. Mantener claves temporales, sin cuenta obligatoria. H20. |
| F05. Completar paquetes regionales | Edificios opcionales con tamaño, progreso y reintento por componente | E03. Modo avión conserva esa capa tras descargarla; su fallo no invalida un mapa vial utilizable; tamaño y cancelación correctos. H13. |
| F06. Continuidad web → Android | Abrir el contrato de viaje Astian con parser probado y vista previa | `MapLinkParser` ya admite enlaces externos, pero falta el contrato Astian. Verificar origen, paradas, modo y opciones; URL malformada se rechaza; App Link HTTPS requiere asociación de dominio y firma release. |
| F07. Cierres que ayudan a decidir | Primero «cierre en tu ruta»; después ofrecer una alternativa explícita | E16 y calidad del backend. No desviar por aviso vencido/fuera de ruta; si falla la alternativa conservar la ruta actual. Verificar que el router admite exclusión del tramo antes de implementarla. |

La recuperación automática de descargas después de muerte del proceso puede seguir a E07 con una cola persistida y reanudación verificada. Evaluar el mecanismo de trabajo en segundo plano según duración y restricciones reales del sistema; cambiar de biblioteca no sustituye ese diseño.

## Validación de cada actualización

### Comprobaciones comunes

1. La prueba específica del problema falla antes del arreglo y pasa después cuando sea una corrección de lógica. Para cambios visuales, capturas y recorrido reproducible.
2. Pruebas unitarias de los módulos afectados y build release con R8. Si cambia `MapScreen`, comprobar también debug y arranque release en dispositivo por sus límites de compilación/verificación.
3. Actualización instalada sobre la versión anterior sin borrar datos. No marcar una entrega estable por haber compilado solamente.
4. Evidencia breve: versión/hash, dispositivo, fixture, configuración, resultado y limitaciones. Adjuntar capturas y métricas necesarias, sin trazas de ubicación personal.
5. Nota de novedades centrada en el resultado para quien conduce. Actualizar la documentación técnica afectada cuando cambie el comportamiento.

Comandos de referencia, desde `apps/android`, con el entorno descrito en [BUILDING.md](BUILDING.md):

```bash
./gradlew :core:testDebugUnitTest :app:testDebugUnitTest
./gradlew :app:assembleRelease
./gradlew :app:lintRelease
```

Estos comandos forman parte del plan de implementación; no se ejecutaron durante esta auditoría documental. Las pruebas Android de interfaz, audio y servicios requieren además emulador o teléfono. Los cambios del contrato comunitario deben ejecutar sus pruebas en `services/api` y comprobar compatibilidad con el cliente anterior.

### Matriz de escenarios

| Escenario | Qué verificar |
| --- | --- |
| Arranque frío y actualización | Permisos, primera carretera visible, nombres, favoritos y configuración conservados |
| Conducir sin destino y con ruta | Jerarquía visual, recentrado, carriles, voz, aviso y mapa sin saltos |
| Giro equivocado y carretera paralela | Recálculo pertinente, sin bucles ni instrucciones de la ruta descartada |
| GPS perdido, antiguo o impreciso | Estado comprensible; no reporte ni llegada falsamente confirmados |
| Túnel y regreso del GPS | Estimación limitada, recuperación fluida y sin adelantar paradas |
| Red lenta, corte y recuperación | UI operativa, mapa que recupera, reportes actualizados y reintentos limitados |
| Modo avión y cruce de regiones | Carreteras, nombres, ruta y capacidades offline prometidas disponibles |
| Llamada, música y Bluetooth | Prioridad, silencio, recuperación de audio y captura liberada |
| PiP, bloqueo de pantalla y Auto | Sesión continua, un solo aviso y finalización desde cualquier superficie |
| Proceso terminado y reapertura | Viaje y paradas recuperables; datos parciales no bloquean el arranque |
| Memoria/temperatura restringidas | No crecimiento sostenido; modelos/capas se liberan; conservar navegación esencial |
| Español, día/noche y texto grande | Instrucciones legibles, números correctos y controles alcanzables |

Usar emuladores de compatibilidad para Android 8/9 y una versión reciente que cubra restricciones de servicios/permisos, además de un teléfono de recursos limitados y uno de referencia. Medir fluidez y voz en dispositivos físicos; validar Android Auto mediante DHU y una conexión real antes de afirmar compatibilidad completa. Los recorridos físicos se realizan con observador o pasajero, sin operar pruebas mientras se conduce.

### Medir rapidez y estabilidad sin inventar una línea base

| Medida | Cómo tomarla | Regla propuesta de decisión |
| --- | --- | --- |
| Primera carretera y nombres visibles | Cronometrar por separado, caché fría/caliente y fuente online/offline | Registrar referencia primero; exigir mejora repetible para publicar una afirmación de rapidez |
| Ruta y recálculo | Tiempo y resultado por proveedor, incluyendo timeout | Ningún bloqueo de UI; sin adoptar respuestas obsoletas |
| Fluidez de mapa | `MapPerf`, `scripts/map-fps.sh` y Perfetto en release | Tres recorridos como mínimo; separar GPU/GL de Compose y controlar temperatura |
| Voz | Tiempo hasta escuchar/capturar, pérdidas, repeticiones y comprensión | Cero frases posteriores a una cancelación válida en los casos de E01 |
| Reportes | Intentos, confirmación real, duplicados, caducidad y recuperación | Ningún éxito falso; ninguna operación pendiente publicada después de caducar |
| Memoria, red y batería | Recorrido de duración y capas fijas, separado por clase de dispositivo | No aceptar crecimiento sostenido ni consumo adicional sin beneficio medido |
| Cierres y ANR | Repeticiones de la matriz y diagnósticos locales | Cero nuevos cierres/ANR reproducibles atribuibles a la entrega |

Estas reglas son criterios de laboratorio propuestos, no porcentajes actuales ni una promesa de estabilidad en toda la población. Si la variación entre ejecuciones es tan grande como la mejora, repetir o retirar la afirmación. Mantener los diagnósticos locales y voluntarios existentes; no introducir telemetría remota como requisito para empezar.

Herramientas existentes para reutilizar: [map-fps.sh](../scripts/map-fps.sh), [MockDrive.java](../scripts/mockdrive/MockDrive.java), [instrumentos de jitter](../scripts/jitter/), replay de recorridos, [suite D-pad](../dpad_test_suite/README.md) y las pruebas de `NavEngine`, `AheadWatch`, `FollowEstimator`, `PmtilesReader` y `NavFraming`.

### Vocabulario breve

| Término | Significado en este plan |
| --- | --- |
| Fix | Una lectura de ubicación, con su fecha, precisión y rumbo cuando existen |
| TTS / ASR | Convertir texto en voz / reconocer lo que dice la persona |
| PiP | Mapa en una ventana flotante pequeña |
| SSE | Conexión por la que el servidor comunica cambios de reportes |
| Main / IO | Hilo que mantiene la interfaz / ejecución destinada a leer archivos o red |
| Tesela | Una pequeña pieza del mapa que se carga según la zona visible |
| Fixture / replay | Datos de prueba controlados / reproducción de un recorrido |
| ANR | La aplicación deja de responder durante demasiado tiempo |
| DHU | Simulador de la pantalla de Android Auto para pruebas |

## Seguimiento sencillo

Mantener una ficha por entrega con estos campos:

```text
Entrega:
Responsable:
Estado: pendiente / en curso / validación / publicada
Problema y escenario que lo reproduce:
Alcance de esta publicación:
Pruebas y dispositivos:
Resultado antes / después:
Versión y hash del APK:
Riesgos o comprobaciones pendientes:
Nota breve de novedades:
```

Una entrega solo cambia a «publicada» al distribuirse el artefacto validado. «Implementada» y «probada en conducción» son estados distintos. Tras cada actualización, revisar su evidencia y elegir la siguiente ficha sin ampliar de forma automática el alcance de la que acaba de terminar.
