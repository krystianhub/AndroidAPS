{
  pkgs,
  lib,
  config,
  inputs,
  ...
}:

{
  languages.java.enable = true;
  languages.python.enable = true;
  languages.kotlin.enable = true;

  packages = [ pkgs.android-tools ];
}
