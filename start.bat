@echo off
:: Kavach opens your browser itself, and a second launch just reopens it.
:: Run from anywhere; the jar sits next to this script.
java -jar "%~dp0kavach.jar" %*
