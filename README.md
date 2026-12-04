# Recursos Humanos — cliente/servidor Java y PostgreSQL

Aplicación académica de consola para gestionar catálogos y empleados. El cliente se comunica con el servidor mediante sockets TCP y el servidor accede a PostgreSQL por JDBC. El esquema y las tablas deben existir previamente: la aplicación no crea ni migra la base de datos.

## Contenido

- [Requisitos](#requisitos)
- [Estructura y rutas](#estructura-y-rutas)
- [Configuración](#configuración)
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
| `cliente/src/main/java/edu/recursoshumanos/client/` | Cliente de consola y transporte socket |
| `cliente/src/test/java/edu/recursoshumanos/client/` | Pruebas de transporte e integración |
| `config/servidor.example.properties` | Plantilla de configuración del servidor |
| `config/cliente.example.properties` | Plantilla de configuración del cliente |
| `.env.example` | Plantilla de variables de entorno, sin contraseña |
| `scripts/load-env.ps1` | Carga `.env` en la sesión actual de PowerShell |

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

Las variables de entorno prevalecen sobre los archivos `.properties`. Como alternativa a `.env`, copia `config/servidor.example.properties` a `config/servidor.properties`, completa los valores localmente y asigna la ruta:

```powershell
$env:RH_CONFIG_FILE = (Resolve-Path .\config\servidor.properties).Path
```

El cliente puede usar `config/cliente.example.properties` mediante `RH_CLIENT_CONFIG_FILE`. Los archivos locales `config/servidor.properties` y `config/cliente.properties` también están excluidos de Git.

## Compilar y ejecutar

Desde la raíz del repositorio:

```powershell
mvn clean verify
mvn clean install
```

Inicia el servidor en una terminal:

```powershell
. .\scripts\load-env.ps1
mvn -pl servidor exec:java
```

Inicia el cliente en otra terminal:

```powershell
mvn -pl cliente exec:java
```

El cliente usa por defecto `127.0.0.1:5050`. Configura `RH_CLIENT_HOST` y `RH_CLIENT_PORT` si necesitas otro destino loopback.

## Pruebas

### Suite normal

```powershell
mvn clean verify
```

No necesita conectarse a PostgreSQL ni escribe en la base. En la última validación pasó 7 pruebas; las 3 pruebas de integración que requieren habilitación explícita se omitieron.

### Integración con PostgreSQL real

Primero configura el acceso a una base de pruebas; luego ejecuta:

```powershell
. .\scripts\load-env.ps1
$env:RH_POSTGRES_INTEGRATION = "true"
mvn clean test
Remove-Item Env:\RH_POSTGRES_INTEGRATION
```

La última ejecución pasó **10/10 pruebas**. Cubre CRUD por TCP, límites de entrada, conexión rechazada, base inaccesible, permisos simulados y rollback real. Las pruebas generan identificadores sintéticos y limpian únicamente sus propios registros al finalizar, verificando que ya no existan. La prueba de permisos inyecta el error en el driver de pruebas; no cambia los permisos del servidor PostgreSQL.

La aplicación solo realiza retiro lógico de empleados; no ofrece un endpoint de borrado físico. La limpieza física de fixtures es responsabilidad del arnés de prueba y usa sentencias parametrizadas con los identificadores y valores sintéticos del caso. Usa una base desechable o de pruebas: si una ejecución se interrumpe antes de la limpieza, revisa sus registros antes de volver a probar. Datos sintéticos de ejecuciones anteriores pueden permanecer.

## Operaciones y límites

- Crear y consultar catálogos de país, ciudad, localización, departamento y cargo.
- Crear, consultar y actualizar empleados; cambiar su departamento/localización.
- Retirar empleados lógicamente y consultar su histórico de retiro.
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
- **Las pruebas PostgreSQL se omiten:** confirma que `RH_POSTGRES_INTEGRATION=true` esté establecido en la misma terminal que ejecuta Maven y que exista la configuración local.
