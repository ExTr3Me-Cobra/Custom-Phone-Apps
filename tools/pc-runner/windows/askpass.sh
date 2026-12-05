#!/bin/sh
# Git's credential prompt helper (run by Git for Windows' own sh). Git asks for a user name, then a
# password, naming the full repo URL (credential.useHttpPath). Only these exact prompts get an
# answer; any other host or repo (say, a Git LFS server named in repo content) gets nothing.
# token_read: read-only on labelrescue-jobs + labelrescue-photos; token_results: write on
# labelrescue-results only.
S=C:/LabelRescueRunner/secrets
R=github.com/ExTr3Me-Cobra/labelrescue
case "$1" in
  "Username for 'https://$R-jobs.git': " | "Username for 'https://$R-photos.git': " | "Username for 'https://$R-results.git': ")
    echo x-access-token ;;
  "Password for 'https://x-access-token@$R-jobs.git': " | "Password for 'https://x-access-token@$R-photos.git': ")
    cat "$S/token_read" ;;
  "Password for 'https://x-access-token@$R-results.git': ")
    cat "$S/token_results" ;;
  *) exit 1 ;;
esac
