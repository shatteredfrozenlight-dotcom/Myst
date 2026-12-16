' Starts Myst without a console window.
Set sh = CreateObject("WScript.Shell")
Set fso = CreateObject("Scripting.FileSystemObject")
here = fso.GetParentFolderName(WScript.ScriptFullName)
sh.CurrentDirectory = here
sh.Run """" & here & "\runtime\bin\javaw.exe"" -Xmx256m -Dmyst.home=""" & here & """ -Dswing.aatext=true -jar """ & here & "\lib\myst.jar""", 0, False
