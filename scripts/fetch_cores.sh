#!/usr/bin/env bash
# Baixa os cores libretro pré-compilados (binários oficiais do buildbot da Libretro) para o APK.
# Nada é compilado aqui. Usado no Termux e no GitHub Actions.
#
# ABIs:
#   armeabi-v7a  OBRIGATÓRIA para os cores leves. É a ARM de 32 bits das Android TVs.
#   arm64-v8a    celulares e TVs de 64 bits. Recebe os cores leves E os pesados.
#
# Cores leves (NES, SNES, GB/GBC, GBA, Mega Drive, PS1, N64) vão nas duas ABIs.
# Cores pesados (PSP, DS, Dreamcast, PS2) vão SÓ em arm64-v8a: a TV ARM32 não os carrega.
#
# Cada binário baixado é conferido pelo cabeçalho ELF (função elf_arch): "armeabi-v7a" precisa
# ser ELF32/ARM e "arm64-v8a" precisa ser ELF64/AArch64. O nome do arquivo ou da URL não prova nada.
#
# Os cores vão para app/src/main/jniLibs/<abi>/ com o prefixo "lib" exigido pelo Android
# (libmgba_libretro_android.so, ...). Os nomes precisam bater com "coreLib" em
# assets/plugins/core_*.json (há um teste unitário que verifica isso).
#
# Uso:  bash scripts/fetch_cores.sh          # só baixa o que falta
#       FORCE=1 bash scripts/fetch_cores.sh  # baixa tudo de novo
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BASE="https://buildbot.libretro.com/nightly/android/latest"
ASSETS="$ROOT/app/src/main/assets/system"

# nome do core no buildbot (sem _libretro_android.so). Obrigatórios nas duas ABIs.
LIGHT_CORES=(
  fceumm                    # Nintendo NES
  quicknes                  # Nintendo NES (alternativa)
  snes9x                    # Super Nintendo
  gambatte                  # Game Boy / Game Boy Color
  gearboy                   # Game Boy / Game Boy Color (alternativa)
  mgba                      # Game Boy Advance
  gpsp                      # Game Boy Advance (alternativa leve)
  genesis_plus_gx           # Mega Drive / Genesis
  picodrive                 # Mega Drive / Genesis (alternativa)
  pcsx_rearmed              # PlayStation
  mupen64plus_next_gles3    # Nintendo 64 (precisa de OpenGL ES 3.0)
  mupen64plus_next_gles2    # Nintendo 64 (alternativa)
)

# Só arm64-v8a (celular). Obrigatórios nessa ABI.
HEAVY_ARM64_CORES=(
  ppsspp                    # PSP
  melonds                   # Nintendo DS
  flycast                   # Dreamcast
  pcsx2                     # PlayStation 2
)

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# Arquitetura real do .so, lida do cabeçalho ELF: arm32 | arm64 | other | notelf
elf_arch() {
  local hex cls mach
  hex="$(od -An -tx1 -N20 "$1" 2>/dev/null | tr -d ' \n')"
  [[ "${hex:0:8}" == "7f454c46" ]] || { echo notelf; return; }  # magic \x7fELF
  cls="${hex:8:2}"      # 01 = 32 bits, 02 = 64 bits
  mach="${hex:36:4}"    # e_machine (little endian): 2800 = ARM, b700 = AArch64
  if [[ "$cls" == "01" && "$mach" == "2800" ]]; then echo arm32
  elif [[ "$cls" == "02" && "$mach" == "b700" ]]; then echo arm64
  else echo other
  fi
}

want_arch() {
  case "$1" in
    armeabi-v7a) echo arm32 ;;
    arm64-v8a) echo arm64 ;;
    *) echo "ABI desconhecida: $1" >&2; return 1 ;;
  esac
}

# fetch_one <abi> <core>  ->  0 = .so válido no lugar; 1 = falhou
fetch_one() {
  local abi="$1" core="$2" want out work cand got
  want="$(want_arch "$abi")"
  out="$ROOT/app/src/main/jniLibs/$abi/lib${core}_libretro_android.so"

  if [[ -s "$out" && "${FORCE:-0}" != "1" && "$(elf_arch "$out")" == "$want" ]]; then
    echo "ok       ($abi, $want) $core"
    return 0
  fi
  rm -f "$out"

  work="$tmp/$abi-$core"
  mkdir -p "$work"
  if curl -fL --retry 3 --retry-delay 2 -sS -o "$work/core.zip" "$BASE/$abi/${core}_libretro_android.so.zip" \
    && unzip -oq "$work/core.zip" -d "$work"; then
    cand="$work/${core}_libretro_android.so"
    if [[ -s "$cand" ]]; then
      got="$(elf_arch "$cand")"
      if [[ "$got" == "$want" ]]; then
        mv "$cand" "$out"
        echo "baixado  ($abi, $got) $core ($(du -h "$out" | cut -f1))"
        return 0
      fi
      echo "descartado ($abi) $core: o .so é '$got', esperado '$want'" >&2
    fi
  fi
  return 1
}

failed=0
for abi in armeabi-v7a arm64-v8a; do
  jni="$ROOT/app/src/main/jniLibs/$abi"
  mkdir -p "$jni"
  keep_list=()

  for core in "${LIGHT_CORES[@]}"; do
    keep_list+=("lib${core}_libretro_android.so")
    fetch_one "$abi" "$core" || { echo "ERRO: core obrigatório ausente/inválido: $core ($abi)" >&2; failed=1; }
  done

  if [[ "$abi" == "arm64-v8a" ]]; then
    for core in "${HEAVY_ARM64_CORES[@]}"; do
      keep_list+=("lib${core}_libretro_android.so")
      fetch_one "$abi" "$core" || { echo "ERRO: core obrigatório ausente/inválido: $core ($abi)" >&2; failed=1; }
    done
  fi

  # Remove restos de execuções antigas que não fazem mais parte da lista desta ABI
  # (ex.: um core pesado que apareceu na pasta ARM32).
  for f in "$jni"/lib*_libretro_android.so; do
    [[ -e "$f" ]] || continue
    keep=0
    for e in "${keep_list[@]}"; do [[ "$(basename "$f")" == "$e" ]] && keep=1; done
    if [[ "$keep" -eq 0 ]]; then rm -f "$f"; echo "removido (fora da lista) $abi/$(basename "$f")"; fi
  done
done

[[ "$failed" -eq 0 ]] || { echo "Build interrompido: faltam cores obrigatórios." >&2; exit 1; }

# O core do PPSSPP precisa de fontes/atlas em <system>/PPSSPP/. O app descompacta no primeiro uso.
mkdir -p "$ASSETS"
pp="$ASSETS/PPSSPP.zip"
if [[ ! -s "$pp" || "${FORCE:-0}" == "1" ]]; then
  curl -fL --retry 3 --retry-delay 2 -sS -o "$pp" "https://buildbot.libretro.com/assets/system/PPSSPP.zip"
  echo "baixado  PPSSPP.zip ($(du -h "$pp" | cut -f1))"
else
  echo "ok       PPSSPP.zip"
fi

echo "Pronto. Cores em: $ROOT/app/src/main/jniLibs/"
