@echo off

rem Runs mill.bat with the Scala Native modules visible, like `mill-native.bat nativelib.native.pythonTest`.
rem
rem - Sets LINKML_NATIVE=1, which shows the Scala Native modules (see mill-build/src/NativeOptional.scala).
rem - Runs without the Mill daemon. The daemon keeps the environment it was started with, so it would
rem   not see LINKML_NATIVE.
rem - Runs on one thread, because Scala Native modules have to compile one at a time (see
rem   mill-build/src/CommonScalaNativeModule.scala). Pass another `-j` to override it, like
rem   `mill-native.bat -j 0 __.native.__.testForked`.
rem
rem mill-native does the same on Linux and macOS.

setlocal
set LINKML_NATIVE=1
call "%~dp0mill.bat" --no-server -j 1 %*
exit /b %ERRORLEVEL%
