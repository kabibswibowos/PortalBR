@echo off
pip install -r requirements.txt
pyinstaller --noconfirm --onedir --windowed --name AbsensiHRD --collect-all customtkinter hrd_app.py
echo Salin config.json dan serviceAccount.json ke folder dist\AbsensiHRD
