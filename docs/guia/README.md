# Guía de Integrated Models

Documentación de uso para desarrolladores que van a consumir esta API y para operadores que van a
configurarla. En español; los identificadores, las claves de configuración y el contenido de los bloques
de código siguen en inglés, porque la API y los ficheros lo están.

Integrated Models es una **librería-plugin**: no hace nada por sí sola. Envuelve a
[BetterModel](https://github.com/toxicity188/BetterModel) y le añade rigs con física, un ciclo de marcha,
decoraciones, vehículos y una capa de IA. Los modelos `.bbmodel` viven en la carpeta de BetterModel; los
rigs viven aquí y apuntan a ellos por nombre.

## Por dónde empezar

| | |
| --- | --- |
| [00 · Instalación](00-instalacion.md) | Requisitos, instalar el plugin, consumir la API, construir. **Empieza aquí.** |
| [01 · Modelos](01-modelos.md) | Obtener el servicio y poner un rig sobre una entidad |
| [02 · Decoraciones](02-decoraciones.md) | Un rig sin entidad debajo: farolas, estandartes, estatuas |
| [03 · Ciclo de vida](03-ciclo-de-vida.md) | Qué pasa al desactivar y al recargar, y **las reglas de hilos que sí tienes que respetar** |
| [04 · Rigs](04-rigs.md) | El formato de fichero completo, con la política de recorte-y-aviso |
| [05 · Física y movimiento](05-fisica-y-movimiento.md) | Las dos capas, los 14 roles de extremidad, y qué está calibrado y qué es suposición |
| [06 · Vehículos](06-vehiculos.md) | Montar, conducir, derrapar, el motor de calor, y la trampa de autoridad cliente/servidor |
| [07 · IA](07-ia.md) | Comportamiento por `Brain` de NMS, y por qué puede estar ausente |
| [08 · Configuración](08-configuracion.md) | Referencia de las claves, y qué **no** es configurable |
| [09 · Construir rigs](09-construir-rigs.md) | Cómo se escribe un rig mirando un modelo concreto, y qué hace cada parte ya dentro del juego. El compañero práctico de 04 |
| [10 · Entrada del jugador](10-inputs.md) | Las doce entradas, las combinaciones, y qué fuente puede **suprimir** |
| [11 · Configuración del consumidor](11-config-del-consumidor.md) | Tus dos ficheros —los mensajes de tu vehículo y la plantilla del HUD de su jinete— y por qué **no** heredas pandastic-core |
| [12 · El controller de un vehículo](12-controlador-de-vehiculo.md) | Comportamiento **con estado** encima de un vehículo: los cinco hooks, sus hilos, avivar un horno manual, meter algo en el HUD de un vehículo ajeno, y cuándo esto **no** es lo que quieres |
| [13 · Estado del servidor](13-estado-del-servidor.md) | `/imhealth` y `/imstats`, qué significa cada cifra, y **las que el informe declara desconocidas** |
| [14 · Rendimiento y coste](14-rendimiento-y-coste.md) | Por qué Paper lo siente más que Folia, qué corre fuera del tick y qué **no puede**, lo que cuesta un modelo y un vehículo por paso, y qué subir primero |
| [15 · El trineo](15-el-trineo.md) | **El ejemplo trabajado**: el primer vehículo real de punta a punta — la raíz y lo que costó elegirla, el rig, los dos locators, el perfil, el controller, y qué sigue sin ejecutarse |

Cuatro comandos, y son los cuatro que hay: **`/imreload`** para recargar sin reiniciar (documentado en
[00 · Instalación](00-instalacion.md#recargar-sin-reiniciar)), **`/imhealth`** y **`/imstats`** para
preguntarle al plugin qué está haciendo ([13](13-estado-del-servidor.md)), y **`/immodels`** para abrir el
vestuario. Los tres primeros son solo operador por defecto, porque sus permisos no están declarados y el
defecto de Bukkit para un permiso no declarado es OP; **`/immodels` no pide ninguno** y lo puede usar
cualquiera.

**Si vienes de la serie `1.x`, empieza por
[Migrar de 1.x a 2.0.0](00-instalacion.md#migrar-de-1x-a-200--tres-cambios-que-rompen).** Son tres
cambios, y dos de ellos compilan igual y se comportan distinto: el renombrado de `Model<T>` a
`EntityModel<T>`, los guardas de `isSpawned()`/`isAlive()`/`hide`/`show` que estaban invertidos, y los
setters de apariencia de un `Vehicle`, que pasaron de ignorarse en silencio a hacer algo.

Si solo vas a leer dos, lee **01** y **03**. El primero es el camino feliz; el segundo es todo lo que te
puede morder. Si vas a escribir un rig, lee **09** antes que **04**. Si vas a hacer un vehículo, lee **06**
entero antes de escribir una línea, después **15**, que es el único vehículo completo que existe y lo
recorre en el orden en que se construyó, y después **12** si tiene comportamiento propio.

## Lo que todavía no funciona

Esta sección existe porque una guía que describe lo que el código *pretende* hacer, y no lo que hace, le
cuesta a un lector una tarde. Está escrita contra el código, no contra las intenciones, y se corrige
cuando el código cambia.

- **Los asientos de un vehículo: hay un rig que por fin los declara sobre locators, y nadie los ha
  resuelto todavía.** El mecanismo está completo —se resuelven al arrancar, se loguea un seat chart, cada
  jinete va sobre un portador invisible que sigue a su locator— y lo que faltaba era un modelo con
  locators. `rigs/sled.yml` es el primero que los nombra: `driverSeat` y `passengerSeat`, con el
  conductor en el índice 0. Lo que **sigue** sin estar hecho, y es lo que importa:
  - los **siete modelos de animales** de `models/` no tienen ni un locator —verificado sobre los
    ficheros—, así que para cualquiera de ellos un asiento sigue saliendo `✖ no such locator` y
    `Vehicle.mount(player)` sigue devolviendo `false`. No hay fallback al hueso ni a la entidad raíz, y
    se arregla en Blockbench. Ver [09 §7](09-construir-rigs.md#7-rigs-de-vehículo-y-asientos);
  - el **`.bbmodel` del trineo no está en este repositorio**, así que sus dos locators son una
    afirmación de segunda mano que este árbol no puede comprobar: un rig carga perfectamente nombrando
    locators que no existen, y la suite de rigs comprueba el fichero y no el asset;
  - y **ningún servidor ha atado un vehículo**, así que **no existe ningún seat chart impreso**, nadie
    se ha montado en nada, y no se ha conducido un metro. El chart que
    [15 §9](15-el-trineo.md#9-el-seat-chart-que-todavía-no-ha-salido-por-ninguna-consola) muestra está
    **derivado del código y de las plantillas de serie**, no copiado de una consola.

  El recorrido completo del trineo —y qué parte de él es código y qué parte es ejecución— está en
  [15 · El trineo](15-el-trineo.md).
- **El balanceo de un vehículo, con un límite que se ve.** Ya **sí** se dibuja: el roll no cabe en la
  rotación de modelo completo del renderer —son dos componentes, pitch y yaw— así que sale doblado en las
  transformaciones por hueso que nuestro pose sink ya enviaba, como una rotación rígida del modelo
  ensamblado que no mueve ningún hueso de su pivote. El límite es quién escribe cada hueso: **el roll
  alcanza solo los huesos que el rig declara** y que no estén bajo la política `renderer`; el resto los
  escribe el renderer, que no tiene roll que escribir, y **se quedan derechos mientras el modelo
  banquea**. No es configuración: un rig pensado para banquear tiene que declarar los huesos que quiere
  que acompañen. Y un rig sin física y sin marcha está en reposo permanente, así que su roll deja de
  actualizarse tras la emisión en la que se asentó. Ver
  [06 §5](06-vehiculos.md#el-balanceo-dos-caminos-distintos-para-tres-ángulos-y-el-límite-que-eso-deja).
- **Subir escalones necesita el adaptador NMS, que ya existe pero puede no estar.** `moveLocal` está
  implementado en la capa NMS: un jar construido con ella escribe en el sitio, con colisión, llevando el
  vertical — así que el escalón **llega a la pantalla**. Un jar construido con
  `-PintegratedModels.nms=false`, o una versión de Minecraft sin adaptador, no tiene `moveLocal`: cada paso
  es una relocalización, la relocalización tira el vertical a propósito, el vehículo sigue conduciendo y
  **no trepa**. Y una segunda condición, ésta sí configurable: un vehículo que **nadie ve** tampoco trepa,
  porque el escalón lo acarrea la misma lectura de terreno que la inclinación y
  `vehicle.yml: terrain.sampleOnlyWhenSeen` la suprime. Se repara al observarlo. Ver
  [14 §6](14-rendimiento-y-coste.md#6-el-deadband-del-muestreo-de-terreno).
- **De `VehicleKind`, dos preguntas no las lee nadie todavía.** `hasFreeVerticalMotion()` e `isBuoyant()`
  están publicadas y **ningún código del plugin las consulta**, así que hoy `SUBMARINE` y `BOAT` honran
  exactamente los mismos términos de terreno y el solver no los distingue. Elegir `SUBMARINE` te da el
  cabeceo por aceleración de un barco y nada más. Y un `FLYER` no puede ganar altura desde esta capa: la
  **tecla** de salto se transporta y no se consume, un pilot sintético no la pulsa nunca, y el
  **lanzamiento** de una rampa es solo de `GROUND`.
- **El seam de navegación de la IA sigue vacío.** `NavigationBridge` está declarado y sin métodos, así que
  para una criatura que no es la raíz de un vehículo el consumidor del `AiIntent` sigues siendo tú. Lo que
  **sí** cambió: la capa de vehículos es ahora el primer consumidor del intent dentro del plugin, por
  `AiPilot`. Ver [07 §10](07-ia.md#10-conducir-un-vehículo-con-un-plan).

Lo que **sí** funciona y antes figuraba aquí:

- **El ciclo de marcha, y ahora con control desde el fichero.** Un `RiggedModel` recibe el ciclo de
  marcha configurado sin que el consumidor pida nada, y el **bloque `gait` del fichero de rig** decide
  qué: `roles` (los 14), `segments`, `facing`, `knee-bend`, `quadruped` y, lo primero de todo, `enabled`.
  Un fichero que no dice nada sigue cayendo en los nombres de hueso convencionales, exactamente como
  antes. Dos cosas que merece la pena saber antes de usarlo: un fichero que declara **cualquier** rol se
  queda la tabla entera, y **un modelo que trae su propio clip de caminar quiere `enabled: false`**, no
  una marcha afinada ni huesos marcados uno a uno: con la política de serie un hueso marcado lo escribe
  solo el renderer, pero la marcha sigue corriendo en los demás, y un hueso que el clip mueve y el
  fichero no marcó sí parpadea. Seis de los ocho rigs que vienen con el plugin declinan por eso, y un
  séptimo —el trineo— declina porque no camina y el convenio le daría un torso igual. Lo que **no** es del rig son las
  amplitudes: siguen en `gait.yml` y son del servidor. Ver [04 §2](04-rigs.md) y
  [05 §9](05-fisica-y-movimiento.md).
- **El culling por observador.** Ya hay bucle: una pasada fuera del tick a 10 Hz y un muestreador por
  jugador en el `EntityScheduler` de ese jugador. Las 11 claves de `view.yml` están **en vigor**. Lo que
  compra no es uniforme y conviene saberlo: para una **decoración** ahorra los paquetes **y** la
  simulación; para un **modelo atado a una entidad** ahorra **solo la simulación**, porque quién recibe las
  actualizaciones de los huesos de una entidad ya lo decide el servidor — con la consecuencia de que un
  jugador que todavía tiene los huesos de un modelo suspendido lo ve dejar de moverse. Y el **muestreador
  por entidad no se para nunca**, porque es lo que publica la posición desde la que se decide. Todo ello en
  [14 §5](14-rendimiento-y-coste.md#5-lo-que-el-culler-ahorra-ahora-y-lo-que-no).

  Y el desfase que esta sección denunciaba **ya está cerrado**: `/imhealth` listaba `VIEW_CULLING` entre
  sus huecos declarados con la frase que decía que el culler no tiene bucle, contradiciendo a una línea de
  la misma consola. Ese hueco se ha borrado del código junto con su clave de `command.yml`; quedan dos,
  los dos verificados. Ver
  [13 §3](13-estado-del-servidor.md#3-las-dos-cifras-que-el-informe-declara-desconocidas).
- **Los menús.** `/immodels` abre el vestuario de modelos para un jugador, con sus 80 claves de
  `menu.yml` en vigor.
- **Las animaciones propias del modelo.** La sección `clips` ya se consume: `ClipSelector` elige
  `idle`/`walk`/`run` por la velocidad del dueño, con histéresis para que no parpadee en el umbral, y
  `render.yml: animationOwnedBonePolicy` ya se lee de verdad con sus tres respuestas. Marcar un hueso
  como `animation-owned` **sí** cambia lo que hacemos con él.

  Con un límite que conviene conocer, porque es del renderer y no nuestro: de la pose animada viva solo
  es alcanzable la **rotación**, por un accesor público de nombre engañoso. La **posición y la escala no
  lo son** — no tienen ventana pública y la variante en espacio de mundo no se puede invertir. Así que un
  clip que keyframea la *posición* de un hueso no se puede reproducir, y por eso el default sigue siendo
  `RENDERER`: todos los ciclos de marcha de estos modelos keyframean posición en el torso.
- **La entrada del jugador.** Las doce entradas se observan y se publican, y el controller es alcanzable
  en `IntegratedModels.getInputController()`. Ver [10](10-inputs.md) para qué fuente puede suprimir qué.
- **La reacción al terreno de un vehículo.** Las cuatro clases de `VehicleKind` existen, los techos de
  ángulo se escalan por lo que el vehículo está haciendo de verdad, el escalón se reparte en su duración, y
  los 22 valores de `vehicle.yml: terrain.*` se leen y se validan. Dos límites honestos, los dos arriba: el
  roll solo alcanza los huesos que el rig declara, y el escalón necesita NMS. Ver
  [06 §4 y §5](06-vehiculos.md).
- **Un vehículo salta cuando se le acaba la rampa, y en el aire no pierde velocidad.** Son dos arreglos en
  dos capas y contestan las dos mitades de un mismo reporte. En el aire las dos velocidades de traslación
  se **transportan**: el solver no llama a `approach`, así que la retención es del **100 %** bit a bit —
  antes un vuelo de 19 ticks con el gas soltado aterrizaba al 68.1 %. Y una pendiente que se acaba
  redirige `launchEfficiency × velocidad × sen θ` **hacia arriba**, escrito en la velocidad propia de la
  entidad raíz, así que **el arco entero lo integra la plataforma** y el salto nunca es un desplazamiento
  que pudiera degradar el paso a teleport. Dos claves nuevas del operador en `vehicle.yml` —y el fichero
  **viene con el salto apagado** (`terrain.groundLaunchEfficiency: 0.0`)— más dos del perfil del vehículo.
  La cifra que hay que comprobar antes de creerse nada la escribe el plugin al arrancar, en la línea
  `Vehicle launches:`. Ver
  [06 · El salto](06-vehiculos.md#el-salto-cuando-al-escalón-se-le-acaba-el-suelo) y
  [15 §6.3](15-el-trineo.md#63-el-salto-las-dos-líneas-que-sledyml-todavía-no-tiene).

  Dos cosas que conviene saber antes de probarlo. **El trineo todavía no salta**: `SledProfiles` construye
  su respuesta al terreno con la forma de compatibilidad, que suple eficiencia cero, así que navicraft
  necesita cinco ediciones (están enumeradas en [15 §6.3](15-el-trineo.md)) y hasta entonces solo tiene la
  mitad horizontal. Y **el paso que cruza el borde todavía lee «en tierra»**, lo cual es deliberado y
  cuesta un 2.4 % del apogeo: lo que ese paso de más le hacía a la pendiente —mezclarla una vez hacia la
  ausencia de lectura, dejando el apogeo en 1.95 bloques en vez de 3.15 e **invirtiendo** el orden de las
  dos carrerillas— se corrigió conservándola, y la tubería entrega ahora la derivación exacta. Está medido
  y escrito en las dos páginas.
- **El movimiento en el sitio de un vehículo, y su rotación mientras se mueve.** Dos cosas que antes no
  llegaban a la pantalla. `moveLocal` está implementado sobre los internos del servidor, así que un paso
  ordinario es una escritura con colisión y no un teleport programado — y la capacidad **se sondea** en vez
  de asumirse, porque un `true` equivocado lanzaría una vez por vehículo y por tick desde dentro del paso de
  una región. Y el empujón de rotación ya **no** está condicionado a que el vehículo esté quieto: lo estaba,
  y como antes todo paso con desplazamiento era un teleport, la inclinación y el cabeceo de un vehículo eran
  visibles **solo aparcado**. Ver
  [06 §11](06-vehiculos.md#la-rotación-sobrevive-a-un-vehículo-en-movimiento).
- **El coste de todo esto, acotado por configuración.** La sonda de terreno —lo único del plugin que lee
  bloques, y lo único que no se puede sacar del tick— tiene cinco claves de muestreo, así que un vehículo
  aparcado lee el suelo una vez cada dos segundos en vez de veinte veces por segundo. Ver
  [14](14-rendimiento-y-coste.md).
- **Comportamiento con estado sobre un vehículo.** `VehicleController` se entrega en el `VehicleSetup`, se
  adapta sobre el mecanismo por asiento —así que los dos ven el mismo `SeatInput`— y se contiene,
  throttlea y desengancha con las dos claves de `input.yml` que ya usaba un handler de entrada. Ver
  [12](12-controlador-de-vehiculo.md).

  Y ya hay **un consumidor real** escrito contra todo lo anterior: el trineo, con su propia raíz, su rig
  de 23 huesos, sus dos asientos, su perfil y su controller moviendo el acelerador, el freno, los
  boosters y la columna de dirección. Está entero en [15 · El trineo](15-el-trineo.md). El límite que se
  encontró por el camino —**no había rotación por hueso en la API publicada**, así que un controller
  podía integrar un ángulo y no podía aplicarlo— **está cerrado** desde 2.0.0:
  `Model.holdBoneRotation(bone, pitch, yaw, roll)` en grados, con `releaseBoneRotation`,
  `releaseAllBoneRotations` e `isBoneRotationHeld`, y mantener un hueso **suspende su propia física**
  mientras dure. Ver [12 §7](12-controlador-de-vehiculo.md).
- **Y se puede girar un hueso para UN SOLO espectador.** `Model.holdBoneRotation(Player, bone, pitch,
  yaw, roll)` en grados, con `releaseBoneRotation(Player, bone)`, `releaseAllBoneRotations(Player)` e
  `isBoneRotationHeld(Player, bone)` — los mismos cuatro, con el espectador delante. El caso es un
  tendero cuya cabeza mira a **cada** jugador por separado, que el hold por modelo no puede dar: ése
  viaja en el `Pose`, que lleva un ángulo por hueso. Tres cosas que hay que saber antes de llamarlo:
  un hueso mantenido de las dos formas **suma** (12° por modelo más 20° por espectador llegan a 32° a
  ese jugador y a 12° al resto); **no suspende física ninguna**, porque el estado del solver es uno por
  modelo y suspenderlo por un espectador pararía el hueso para los otros treinta y nueve; y mientras el
  hold esté puesto el hueso y todo lo que cuelgue de él se envía **una vez por espectador**, con su
  propia tasa, `render.yml: viewerEmissionHz`. Un jugador que se va se olvida solo.
- **Un vehículo con motor, dirección que cuesta a velocidad, y un HUD para el jinete.** Tres cosas que
  llegaron juntas en 2.1.0 porque cada una lee los valores de las otras dos. El **horno** se calienta con
  el gas y el derrape, se enfría con la inercia y mucho más rápido frenando, y lo que compra son punta y
  **par** —el par es de donde sale la sensación— con un boost que pasa a ser una ráfaga con enfriado si
  el fichero lo pide. La **dirección** pierde autoridad con la velocidad, que es trabajo nuevo y no un
  ajuste: antes el ritmo de giro no dependía de la velocidad en absoluto. Y el **HUD** es mecanismo del
  motor y texto del consumidor, con un registro de ranuras con nombre para que un tercer plugin pueda
  poner algo en la línea de un vehículo que no creó. Siete claves de `vehicle.yml`, **ningún fichero
  nuevo** del lado del motor, y dos ficheros nuevos del lado del consumidor. Ver
  [06 §5.2](06-vehiculos.md#52-el-motor-calor-que-se-gana-y-dirección-que-cuesta-a-velocidad),
  [11 §7](11-config-del-consumidor.md), [12 §8 y §9](12-controlador-de-vehiculo.md) y
  [15 §6.2](15-el-trineo.md).

  Dos cosas que conviene saber de entrada. **La penalización por sobrecalentamiento no existe** y está
  aplazada a propósito, sin ningún coeficiente neutro haciendo de sustituto. Y **`MotorTransmission.MANUAL`
  es alcanzable y nadie la conduce**: navicraft no trae fogonero, así que un vehículo cuyo fichero diga
  `MANUAL` y nadie avive mezclará su calor hacia cero.
- **Y algo de fuera le puede meter o quitar calor al horno.** `Vehicle.addHeat(float)`, una fracción con
  signo de la escala completa: **una sola api usada con dos signos**, que es lo que hace que un item de
  carrera que acelera a tu tripulación y otro que enfría a la de delante sean el mismo mecanismo. Tres
  cosas antes de usarla. Es un **delta que se acumula**, no un nivel que pisa, así que dos entregas entre
  dos pasos llegan las dos. Es un **escalón sin clave de duración**, porque la ley de enfriado del propio
  motor ya *es* el decaimiento —un regalo se va solo en cuanto sueltas el gas y se conserva mientras
  aceleres— y una segunda curva en un segundo fichero no se podría conciliar con la primera. Y **no añade
  ningún límite**: el calor ya está recortado a `[0, 1]` y ya entra en los dos productos entre ficheros
  que el motor valida, cosa que un multiplicador temporal de velocidad no cumpliría. Lo honran los dos
  ejes de transmisión, al contrario que `stokeMotor`; devuelve `false` para un vehículo muerto y para uno
  **sin horno**, para que el carro de heno de otro plugin no sea calentable por un tercero. Ver
  [06 §5.3](06-vehiculos.md#53-meterle-calor-al-horno-desde-fuera-addheat).
- **Conducir un vehículo con un plan de IA.** `VehicleBinder.createPiloted(...)` instala un plan en un
  `Mob` que **es** la raíz y sintetiza las teclas del jinete a partir del `AiIntent`, así que un vehículo
  autónomo sigue obedeciendo el perfil, el umbral de teleport y los techos de terreno. Con una tensión que
  hay que leer antes de intentarlo —la raíz tiene que ser un `Mob`, y el consejo de autoridad de
  [06 §1](06-vehiculos.md) dice que elijas un `ArmorStand`— explicada entera en
  [07 §10](07-ia.md#10-conducir-un-vehículo-con-un-plan).
- **Preguntarle al plugin qué está haciendo.** `/imhealth` y `/imstats`, siete partes y catorce cifras, con
  las tres que no son medibles **declaradas** en vez de adivinadas. Ver [13](13-estado-del-servidor.md).

Una cosa más que conviene saber antes de empezar: **todos los modelos salen de un único tipo raíz,
`Model`.** Un `RiggedModel` sobre una entidad, una `Decoration` sin nada debajo, un `Vehicle` que alguien
monta y un `EntityModel` de la API de componentes son los cuatro un `Model`: misma identidad, mismo
`despawn()`/`close()`, mismo `isSpawned()`, mismo vocabulario de apariencia. Y `getModelManager()` es el
registro de todos ellos, que los binders rellenan solos — para poner un rig en el mundo sigues usando los
binders de [01](01-modelos.md).

## Lo que un servidor real ya ha confirmado, y lo que sigue sin confirmar

Esta sección decía «nada de este proyecto se ha ejecutado contra un servidor». Ya no es cierto, y lo que
cambió merece decirse con precisión en lugar de ascenderse a «funciona».

**Lo que la ejecución sí resolvió.** El jar construido del árbol de trabajo se instaló en un **Paper
26.3.build.175** —no Folia— con **BetterModel 3.6.0** y Java 25.0.2, arrancó (`Done (15.848s)`) y se paró
limpio, sin proceso colgado y con código de salida cero. De las líneas de ese arranque se siguen, y solo
se siguen, estas cosas:

- **El backend de render se resuelve de verdad.** `Rendering backend active: BetterModel` es la primera
  sentencia del arranque, así que el descubrimiento por `ServiceLoader` **a través del jar sombreado**
  funciona en un servidor real. Era una duda razonable y está zanjada.
- **La configuración carga y valida** (`revision 1`), y los **ocho rigs** que `rigs/` tenía entonces —los
  siete de animales más el `example.yml` que se escribe en el primer arranque— **cargan en un servidor
  real**, no solo en la suite. El rig del trineo **no está en esa cuenta**: se escribió después, así que
  lo que lo respalda es la suite (`ShippedRigsTest`, que exige cero diagnósticos) y no esta ejecución.
- **La capa NMS se carga y se enlaza.** La línea `Input capture: platform events + connection packets` es
  la rama «adaptador presente»: el adaptador se encontró por `META-INF/services` dentro del jar, y la
  verificación de forma del paquete de entrada —clase localizada por nombre, `record`, un componente que
  es un `record` de exactamente siete booleanos, los ocho accesores alcanzables— **pasó contra las clases
  reales de Paper 26.3**.
- **Los bucles fuera del tick arrancan con las tasas configuradas**: el arranque las anuncia (60 Hz de
  simulación, 10 Hz de emisión con ventana de 2 ticks, culling cada 2 ticks hasta 48 bloques y 16
  omnidireccionales). Es lo que el plugin dice que va a hacer, no una medida de su periodo real.
- **El apagado no dejó nada vivo.** El servidor paró limpio, sin proceso colgado y sin bloqueo de mundo
  retenido, que es exactamente el fallo que el orden de `shutdown()` existe para evitar.

**Lo que sigue sin confirmar, exactamente igual que antes.** La ejecución cubre el arranque y el apagado;
**ninguna línea de ella es un modelo en pantalla**, así que nada de lo que sigue mejoró. Y hay un límite
más que conviene decir antes de la lista, porque explica la mitad de ella: **ninguna ejecución ha podido
lanzar un comando ni meter un jugador en el mundo**. Lo que se ha visto es lo que el plugin escribe en la
consola al arrancar y al pararse, y nada más — así que todo lo que necesita que alguien *pida* algo
(`/imreload`, `/immodels`, crear un vehículo, montarse) sigue siendo una afirmación sobre el código:

- La pose de reposo reconstruida, si el transformador de display copia sus vectores, el camino de paquetes
  de punta a punta, y cómo se entrelaza un hueso que BetterModel anima y nosotros posamos a la vez.
- La sonda de terreno —dos columnas de bloques, una de ellas posiblemente de otra región— **nunca se ha
  leído en un servidor**, y el `moveLocal` del adaptador **nunca se ha ejecutado**: que el escalón se vea
  sigue siendo una afirmación sobre el código.
- **Nadie ha saltado.** Las cifras del salto son aritmética sobre la recurrencia de la plataforma leída del
  bytecode, y la suite las conduce entera fuera del tick; lo que ninguna de las dos cosas puede decir es si
  el arco se lee como **un** arco en un cliente en vez de como diecinueve pasos, si la bandera de apoyo de
  una raíz real cambia una vez en cada sentido, si el jinete se queda en el asiento, y —lo primero que hay
  que comprobar— si la pendiente **se satura sobre geometría de verdad**, porque el intervalo de muestreo
  de la sonda puede hacer que el paso del borde reutilice la lectura de la rampa. Todo ello, con cómo
  comprobarlo, en [15 §10](15-el-trineo.md#10-qué-está-comprobado-y-qué-no).
- **Nada que dependa de un asiento, y ahora por un motivo distinto del de antes.** Esta línea decía que
  ningún modelo tenía locator; `rigs/sled.yml` ya nombra dos. Lo que no ha pasado es el **bind**: un
  vehículo existe cuando un consumidor llama a `VehicleBinder.create`, eso se pide con un comando, y
  ninguna ejecución ha podido lanzar ninguno. Así que **ningún seat chart se ha impreso nunca**, ningún
  locator se ha resuelto contra un modelo vivo, y nadie se ha montado. El chart de
  [15 §9](15-el-trineo.md#9-el-seat-chart-que-todavía-no-ha-salido-por-ninguna-consola) está derivado del
  código, y se dice allí.
- **Folia.** La ejecución fue en Paper, que tiene un solo hilo de mundo. Todo el razonamiento de regiones
  —qué hilo posee qué, qué cruza una frontera, qué se difiere— sigue siendo razonamiento sobre el código.
- Las cifras de los ejemplos de [06](06-vehiculos.md) están **elegidas, no medidas**, y lo mismo las del
  perfil del trineo de [15](15-el-trineo.md): son claves de un YAML, así que ajustarlas es una edición.
- **Nada del motor se ha oído ni se ha visto.** Cuatro cosas concretas, todas fuera del alcance de una
  suite: si `block.furnace.fire_crackle` solapa de forma aceptable a 4 Hz (el riesgo no verificado más
  grande, y la razón entera de que `engine_sends_per_second` sea una clave), el recorte real de tono del
  cliente, si el paquete de action bar llega y cómo se desvanece, y si los glifos de la línea del HUD se
  dibujan en la fuente por defecto — todos salen de bloques Unicode que este repositorio ya demuestra que
  se dibujan, pero demostrado no es visto. Ver [15 §10](15-el-trineo.md#10-qué-está-comprobado-y-qué-no).

Y lo mismo vale para el rendimiento: las cifras de [14](14-rendimiento-y-coste.md) son **asignaciones
medidas por el contador del JVM desde la suite de tests**, más recuentos de llamadas. **Ni un milisegundo de
tick, ni un paquete, ni una lectura de bloque real se ha medido en ninguna parte de este proyecto.**

Las constantes cosméticas de la marcha — amplitudes, balanceo, respiración, los ángulos del tobillo —
fueron **elegidas, no medidas**, y nunca se han visto sobre un modelo. Son claves de `gait.yml`, así que
ajustarlas es editar un YAML, no recompilar. [05](05-fisica-y-movimiento.md) dice exactamente cuáles.
