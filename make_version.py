"""Writes version.txt: the details Windows shows for "Basilisk 7.exe" (Properties > Details).
Run by the build:  python make_version.py <build number>"""
import sys

build = int(sys.argv[1]) if len(sys.argv) > 1 and sys.argv[1].isdigit() else 0
text = f'''VSVersionInfo(
  ffi=FixedFileInfo(filevers=(1, 0, {build}, 0), prodvers=(1, 0, {build}, 0), mask=0x3f, flags=0x0, OS=0x40004,
                    fileType=0x1, subtype=0x0, date=(0, 0)),
  kids=[
    StringFileInfo([StringTable('040904B0', [
      StringStruct('CompanyName', 'Cobra'),
      StringStruct('FileDescription', 'Basilisk 7'),
      StringStruct('FileVersion', '1.0.{build}.0'),
      StringStruct('InternalName', 'Basilisk 7'),
      StringStruct('OriginalFilename', 'Basilisk 7.exe'),
      StringStruct('ProductName', 'Basilisk 7'),
      StringStruct('ProductVersion', '1.0.{build}.0')])]),
    VarFileInfo([VarStruct('Translation', [1033, 1200])])
  ]
)
'''
open('version.txt', 'w', encoding='utf-8').write(text)
print('version.txt written for build', build)
