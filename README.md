# Recursos Humanos — cliente/servidor Java y PostgreSQL

Aplicación académica de escritorio para gestionar catálogos y empleados. El cliente Swing se comunica con el servidor mediante sockets TCP y el servidor accede a PostgreSQL por JDBC. El esquema y las tablas deben existir previamente: la aplicación no crea ni migra la base de datos.

## Contenido

- [Requisitos](#requisitos)
- [Estructura y rutas](#estructura-y-rutas)
- [Diseño visual en NetBeans](#diseño-visual-en-netbeans)
- [Configuración](#configuración)
- [Consultas configurables](#consultas-configurables)
- [Compilar y ejecutar](#compilar-y-ejecutar)
- [Pruebas](#pruebas)
- [Operaciones y límites](#operaciones-y-límites)
- [Seguridad y datos](#seguridad-y-datos)
- [Solución de problemas](#solución-de-problemas)

## Requisitos

- JDK 25 o posterior. El proyecto configura `maven.compiler.release=25`; se validó con JDK 26.0.2.1.
- Apache Maven 3.9.x.
- PostgreSQL con una base llamada `recursos_humanos`, el esquema `datos` y las siete tablas existentes:
  `paises`, `ciudades`, `localizaciones`, `departamentos`, `cargos`, `empleados` e `historico`.
- Un usuario PostgreSQL con permisos para las operaciones de la aplicación.
- Windows PowerShell para los comandos de esta guía. Maven y Java también pueden ejecutarse desde otros sistemas operativos.

## Estructura y rutas

| Ruta | Contenido |
|---|---|
| `pom.xml` | Reactor Maven raíz y configuración común |
| `common/src/main/java/edu/recursoshumanos/protocol/` | DTO JSON y framing del protocolo TCP |
| `servidor/src/main/java/edu/recursoshumanos/server/` | Servidor TCP, configuración y acceso JDBC |
| `servidor/src/test/java/edu/recursoshumanos/server/` | Pruebas unitarias de validación |
| `cliente/src/main/java/edu/recursoshumanos/client/` | Interfaz Swing, formulario editable de NetBeans y transporte socket |
| `cliente/src/test/java/edu/recursoshumanos/client/` | Pruebas de transporte e integración |
| `config/consultas.json` | Catálogo de consultas de solo lectura cargado por el servidor |
| `config/servidor.example.properties` | Plantilla de configuración del servidor |
| `config/cliente.example.properties` | Plantilla de configuración del cliente |
| `.env.example` | Plantilla de variables de entorno, sin contraseña |
| `scripts/load-env.ps1` | Carga `.env` en la sesión actual de PowerShell |

## Diseño visual en NetBeans

El cliente abre una ventana Swing con navegación para empleados, catálogos, histórico, consultas y configuración. Los módulos de entidades muestran tablas no editables, búsqueda, filtros, paginación y acciones mediante diálogos. Las solicitudes de red se serializan fuera del hilo de interfaz; la ventana presenta el estado de conexión.

`ClientFrame.form` contiene los paneles principales y los layouts del `JFrame`. La navegación, los controles y los paneles internos se construyen en Java. Conserva juntos `ClientFrame.java` y `ClientFrame.form`. El punto de entrada gráfico es `edu.recursoshumanos.client.ClientMain`.

El servidor también ofrece una ventana Swing de control con escucha detenida al abrir, edición del endpoint loopback, estados TCP y PostgreSQL, métricas y eventos técnicos. Al pulsar **Iniciar**, primero valida las credenciales y el esquema mediante consultas de solo lectura. El panel del servidor está construido en Java y su punto de entrada en NetBeans es `edu.recursoshumanos.server.ServerGuiMain`.

## Configuración

### Opción A: archivo `.env` local

La aplicación Java no lee `.env` automáticamente. Crea una copia local de la plantilla, completa el usuario y la contraseña en ese archivo privado y cárgalo en cada terminal que vaya a ejecutar Maven:

```powershell
Copy-Item .env.example .env
# Edita .env localmente; no agregues la contraseña a .env.example.
. .\scripts\load-env.ps1
```

`.env` está excluido de Git; solo se publica `.env.example`, que deja `RH_DB_PASSWORD` vacío. El cargador admite líneas `NOMBRE=valor` y comentarios que comienzan con `#`; no imprime valores. También puedes configurar las variables manualmente en PowerShell.

### Variables

| Variable | Requerida | Valor inicial | Uso |
|---|---:|---|---|
| `RH_DB_URL` | Sí | `jdbc:postgresql://localhost:5432/recursos_humanos` | URL JDBC del servidor |
| `RH_DB_USER` | Sí | Vacío | Usuario PostgreSQL autorizado |
| `RH_DB_PASSWORD` | Sí | Vacío en la plantilla | Contraseña local; no la publiques |
| `RH_SERVER_HOST` | No | `127.0.0.1` | Dirección de escucha; solo se permite loopback |
| `RH_SERVER_PORT` | No | `5050` | Puerto TCP del servidor, entre 1 y 65535 |
| `RH_CLIENT_HOST` | No | `127.0.0.1` | Dirección del servidor a la que se conecta el cliente |
| `RH_CLIENT_PORT` | No | `5050` | Puerto TCP de destino |
| `RH_CONFIG_FILE` | No | Sin valor | Ruta a propiedades privadas del servidor |
| `RH_CLIENT_CONFIG_FILE` | No | Sin valor | Ruta a propiedades privadas del cliente |
| `RH_QUERIES_FILE` | No | `config/consultas.json` | Ruta al catálogo JSON de consultas de solo lectura del servidor |

Las variables de entorno prevalecen sobre los archivos `.properties`. Como alternativa a `.env`, copia `config/servidor.example.properties` a `config/servidor.properties`, completa los valores localmente y asigna la ruta:

```powershell
$env:RH_CONFIG_FILE = (Resolve-Path .\config\servidor.properties).Path
```

El cliente puede usar `config/cliente.example.properties` mediante `RH_CLIENT_CONFIG_FILE`. Los archivos locales `config/servidor.properties` y `config/cliente.properties` también están excluidos de Git.

La GUI del cliente guarda el endpoint en `%USERPROFILE%\.crud-th\client.properties`; la GUI del servidor guarda únicamente host y puerto en `%USERPROFILE%\.crud-th\server-listener.properties`. Estas preferencias no guardan credenciales. En el cliente se puede cambiar el endpoint para la sesión; al reiniciar, `RH_CLIENT_HOST`, `RH_CLIENT_PORT` o `RH_CLIENT_CONFIG_FILE` prevalecen cuando definen el destino. En el servidor, los campos controlados por `RH_SERVER_HOST`/`RH_SERVER_PORT` quedan bloqueados. El servidor solo acepta direcciones loopback.

## Consultas configurables

El servidor carga [config/consultas.json](config/consultas.json) al iniciar. Usa `RH_QUERIES_FILE` para elegir otra ubicación y reinicia el servidor para aplicar cambios. El catálogo incluye consultas de empleados por cargo y departamento, geografía e histórico de retiros.

Para agregar una consulta, usa como plantilla una definición del JSON. Asigna un ID único, configura un `SELECT` sobre las tablas permitidas del esquema `datos` y haz coincidir `ordenEstable` con el `ORDER BY`. Declara los filtros con marcadores `?` y parámetros tipados en el mismo orden. El servidor valida el catálogo al arrancar, aplica el límite de filas y el tiempo de espera configurados y ejecuta las consultas en modo de solo lectura. La pantalla **Consultas** muestra los campos de filtro y los resultados paginados a partir de los metadatos que recibe del servidor.

## Compilar y ejecutar

Desde la raíz del repositorio:

```powershell
mvn clean install
```

Este primer paso compila e instala los módulos `common`, `servidor` y `cliente` en el repositorio local de Maven. Es necesario antes de usar **Run** en NetBeans si se abrió `cliente/` como proyecto separado; de lo contrario, Maven no encuentra los artefactos internos `common` y `servidor`.

Inicia el servidor en una terminal; el comando predeterminado abre el JFrame del servidor:

```powershell
. .\scripts\load-env.ps1
mvn -pl servidor exec:java
```

Para usar el modo consola:

```powershell
. .\scripts\load-env.ps1
mvn -pl servidor exec:java -Dexec.mainClass=edu.recursoshumanos.server.ServerMain
```

La ventana JFrame abre detenida; configura/guarda el endpoint e inicia la escucha manualmente. El cierre solicita el apagado ordenado del listener y los clientes. Si NetBeans sigue ejecutando `ServerMain`, recarga el proyecto Maven y verifica que la clase principal del módulo `servidor` sea `edu.recursoshumanos.server.ServerGuiMain`.

Inicia el cliente en otra terminal:

```powershell
mvn -pl cliente exec:java
```

Se abrirá la ventana gráfica. El cliente usa por defecto `127.0.0.1:5050`; puedes cambiar y guardar el endpoint desde la interfaz para la sesión y las siguientes ejecuciones que no tengan una fuente de mayor prioridad. Las altas y modificaciones siguen enviándose al servidor TCP; la interfaz no se conecta directamente a PostgreSQL.

## Pruebas

### Suite normal

```powershell
mvn clean verify
```

La suite predeterminada ejecuta pruebas de protocolo, servicios del servidor, transporte TCP e interfaz Swing. Las integraciones con PostgreSQL requieren activación explícita.

### Integración con PostgreSQL aislado

Las pruebas de integración escriben y limpian fixtures. No las apuntes a la base de uso normal. Requieren una instancia local desechable y aislada, con el nombre `recursos_humanos` y el esquema esperado; debe escuchar en un puerto distinto del configurado para la aplicación. La suite exige URL, usuario y contraseña de prueba explícitos, confirmación de aislamiento y rechaza el endpoint de aplicación configurado.

```powershell
$env:RH_POSTGRES_TEST_ISOLATED = "true"
$env:RH_POSTGRES_TEST_URL = "jdbc:postgresql://127.0.0.1:5433/recursos_humanos"
$env:RH_POSTGRES_TEST_USER = "<usuario de la instancia desechable>"
$secureTestPassword = Read-Host "Contraseña de la instancia desechable" -AsSecureString
$env:RH_POSTGRES_TEST_PASSWORD = [System.Net.NetworkCredential]::new("", $secureTestPassword).Password
$env:RH_POSTGRES_INTEGRATION = "true"
mvn clean test
Remove-Item Env:\RH_POSTGRES_INTEGRATION, Env:\RH_POSTGRES_TEST_ISOLATED, `
    Env:\RH_POSTGRES_TEST_URL, Env:\RH_POSTGRES_TEST_USER, Env:\RH_POSTGRES_TEST_PASSWORD
Remove-Variable secureTestPassword
```

En la verificación del 4 de diciembre de 2026 pasaron 58 pruebas y se omitieron las 3 integraciones con PostgreSQL. La prueba de permisos simula el error en el driver de pruebas.

La aplicación solo realiza retiro lógico de empleados; no ofrece un endpoint de borrado físico. La limpieza de fixtures pertenece al arnés y solo es admisible en la instancia desechable indicada. Si una ejecución se interrumpe, descarta esa instancia antes de repetir. No habilites estas pruebas con `config/servidor.properties` ni con credenciales de la base instalada.

## Operaciones y límites

- Crear, consultar y actualizar catálogos de país, ciudad, localización, departamento y cargo.
- Crear, consultar y actualizar empleados; cambiar su departamento/localización.
- Retirar empleados lógicamente y consultar su histórico de retiro.
- Ejecutar consultas JSON predefinidas, filtradas por parámetros tipados, con paginación y solo lectura.
- Consultar y filtrar registros en tablas Swing no editables; modificar datos mediante diálogos y operaciones TCP.
- El servidor valida conexión y estructura requerida al arrancar mediante consultas de solo lectura.
- El servidor escucha exclusivamente en loopback; no es una configuración para acceso remoto.
- La aplicación no incorpora autenticación de usuarios. Protege las credenciales de PostgreSQL y limita la base a una instancia de pruebas cuando ejecutes integraciones.

## Seguridad y datos

- No guardes credenciales en el repositorio, README, comandos versionados ni `.env.example`.
- Mantén `.env` y los archivos `config/*.properties` privados fuera del control de versiones.
- La aplicación no crea tablas, no ejecuta migraciones ni acepta SQL enviado por el cliente.
- No uses datos personales reales para probar. Las integraciones generan valores sintéticos.

## Solución de problemas

- **El servidor no inicia:** comprueba `RH_DB_URL`, `RH_DB_USER`, `RH_DB_PASSWORD`, permisos y que PostgreSQL esté escuchando. Verifica que existan la base, el esquema y las siete tablas requeridas.
- **El cliente no conecta:** confirma que el servidor responde en loopback y que `RH_CLIENT_HOST`/`RH_CLIENT_PORT` coinciden con `RH_SERVER_HOST`/`RH_SERVER_PORT`.
- **Maven o Java no se encuentra:** instala Maven 3.9.x y un JDK 25 o posterior; abre una terminal nueva y verifica `mvn -version` y `java -version`.
- **NetBeans indica que faltan `common` o `servidor`:** ejecuta `mvn clean install` desde la raíz del repositorio; no ejecutes el cliente como módulo aislado antes de instalar el reactor.
- **Las pruebas PostgreSQL se omiten:** solo habilítalas si tienes una instancia desechable aislada; establece todas las variables `RH_POSTGRES_TEST_*` y `RH_POSTGRES_INTEGRATION` según la sección de pruebas.
