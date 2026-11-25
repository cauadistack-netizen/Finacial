@echo off
title AirTouch PC
cd /d "%~dp0"
set PY=python
where py >nul 2>nul
if %errorlevel%==0 set PY=py -3
if not exist ".venv\Scripts\python.exe" (
  echo Preparando pela primeira vez, pode demorar alguns minutos...
  %PY% -m venv .venv
  if errorlevel 1 goto nopython
)
".venv\Scripts\python.exe" -m pip install --disable-pip-version-check -q -r requirements.txt
if errorlevel 1 goto piperr
echo AirTouch PC aberto. Pode deixar esta janela minimizada.
".venv\Scripts\python.exe" airtouch_pc.py
if errorlevel 1 pause
exit /b 0
:nopython
echo.
echo Nao achei o Python. Instale o Python 3.11 ou 3.12 em https://www.python.org/downloads/
echo e marque a opcao "Add python.exe to PATH" na instalacao.
pause
exit /b 1
:piperr
echo.
echo Deu erro ao instalar. Confira a internet. Use Python 3.9 a 3.12.
pause
exit /b 1
