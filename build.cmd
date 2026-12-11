@echo off

if not exist datapoly-manager\src\main\resources\index.html (
  echo [WARN] Built-in UI is not built: the package will contain no management UI.
  echo        Build it first with Node 24 (`npm run build`) or Docker (`sh build-ui.sh`),
  echo        see docs/zh/build-deploy.md.
  echo.
)

echo "Clean Project ..."
call mvn clean -f pom.xml || goto fail

echo "Build Project ..."
rem -DskipTests (not -Dmaven.test.skip=true): skip running the tests but keep compiling them, same as build.sh
rem (broken test sources surface here instead of later in CI)
call mvn package -f pom.xml -DskipTests || goto fail

:exit
pause
exit /b 0

:fail
echo [ERROR] Build failed, see the messages above.
pause
exit /b 1