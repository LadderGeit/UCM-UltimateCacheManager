@echo off
REM Headless checks. No test framework, no dependencies.
REM   test.bat                                       fixtures only
REM   test.bat "<cache-toml>"   toml root OR an interface folder; both are derived
REM   test.bat "<cache-toml>" "<npcs\drops folder>"  also round-trips every drop table
setlocal
cd /d "%~dp0"

REM Always rebuild. Checking for a sentinel .class cannot notice a NEW source
REM file, which silently ran stale tests twice already. javac on this tree takes
REM a couple of seconds - not worth the class of bug.
call "%~dp0build.bat"
if errorlevel 1 exit /b 1

REM The path may be the cache toml root or an interface folder; the widget
REM suites want the interface folder and the model suite wants the root, so
REM both are derived from whichever one was given.
set "ROOT=%~1"
set "IFACE=%~1"
if exist "%~1\1_patches\interface" set "IFACE=%~1\1_patches\interface"

set FAILED=0

echo.
echo === TOML model ===
java -cp "out;..\lib\*" com.ucm.test.TomlTests "%IFACE%"
if errorlevel 1 set FAILED=1

echo.
echo === Widget templates ===
java -cp "out;..\lib\*" com.ucm.test.WidgetTemplateTests "%IFACE%"
if errorlevel 1 set FAILED=1

echo.
echo === Reparent ===
java -cp "out;..\lib\*" com.ucm.test.ReparentTests "%IFACE%"
if errorlevel 1 set FAILED=1

echo.
echo === Reorder ===
java -cp "out;..\lib\*" com.ucm.test.ReorderTests "%IFACE%"
if errorlevel 1 set FAILED=1

echo.
echo === Naming + clipboard ===
java -cp "out;..\lib\*" com.ucm.test.NamingClipboardTests "%IFACE%"
if errorlevel 1 set FAILED=1

echo.
echo === OBJ export ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ObjExportTests "%ROOT%"
if errorlevel 1 set FAILED=1

echo.
echo === Model encoder ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ModelEncoderTests "%ROOT%"
if errorlevel 1 set FAILED=1

echo.
echo.
echo === Rasteriser ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.RasteriserTests "%ROOT%"
if errorlevel 1 set FAILED=1

echo.
echo === Render walk ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.RenderWalkTests "%IFACE%"
if errorlevel 1 set FAILED=1

echo.
echo === Layout engine (vs the JS oracle) ===
java -cp "out;..\lib\*" com.ucm.test.LayoutTests
if errorlevel 1 set FAILED=1

echo.
echo === Interface layers ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.LayerTests %1
if errorlevel 1 set FAILED=1

echo.
echo === Adding components ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ComponentTests
if errorlevel 1 set FAILED=1

echo.
echo === Fonts ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.FontTests
if errorlevel 1 set FAILED=1

echo.
echo === Drop tables (format-preserving round-trip) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.DropTests %2
if errorlevel 1 set FAILED=1

echo.
echo === Terrain heights (vs the client's own HeightCalc) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.TerrainTests %1
if errorlevel 1 set FAILED=1

echo.
echo === .dat map import and the map library ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.DatMapsTests
if errorlevel 1 set FAILED=1

echo.
echo === Saving regions into a server's customs/maps ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.CustomMapsTests
if errorlevel 1 set FAILED=1

echo.
echo === Saving items into a server's customs/items ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.CustomItemsTests
if errorlevel 1 set FAILED=1

echo.
echo === Saving npcs into a server's customs/npcs ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.CustomNpcsTests
if errorlevel 1 set FAILED=1

echo.
echo === Interfaces from a packed cache and a server's customs/interfaces ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.CustomInterfacesTests
if errorlevel 1 set FAILED=1

echo.
echo === A server's wiki-format drop tables ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ServerDropsTests
if errorlevel 1 set FAILED=1

echo.
echo === A model made into a server's new object (customs/models, customs/objects) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.CustomObjectsTests
if errorlevel 1 set FAILED=1

echo.
echo === A server's npcs, edited in the World Editor ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ServerSpawnsTests
if errorlevel 1 set FAILED=1

echo.
echo === A server's shop files and shop links ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ShopFileTests
if errorlevel 1 set FAILED=1

echo.
echo === The Shop Manager, spoken to over the pipe ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ShopsEngineTests
if errorlevel 1 set FAILED=1

echo.
echo === Where a packed cache's server keeps its files ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ServerLayoutTests
if errorlevel 1 set FAILED=1

echo.
echo === Tile shapes (vs the shipped table) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.TileShapeTests
if errorlevel 1 set FAILED=1

echo.
echo === Surface colours (vs the flat view) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.SurfaceTests %1
if errorlevel 1 set FAILED=1

echo.
echo === Map parity (vs the client's own drawing) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.MapParityTests %1
if errorlevel 1 set FAILED=1

echo.
echo === Scene: texels, face priority, contouring ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.SceneTests %1
if errorlevel 1 set FAILED=1

echo.
echo === Models3D: per-model tables let go of unused models ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.Models3DMemoryTests
if errorlevel 1 set FAILED=1

echo.
echo === Ground colours ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.GroundColourTests %1
if errorlevel 1 set FAILED=1

echo.
echo === Item definitions ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ItemTests %1
if errorlevel 1 set FAILED=1

echo.
echo === Patch layers (a patch file is a whole definition) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.PatchTests %1
if errorlevel 1 set FAILED=1

echo.
echo === Packed cache ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.PackedCacheTests %1
if errorlevel 1 set FAILED=1

echo.
echo === Models ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ModelTests %1
if errorlevel 1 set FAILED=1

echo.
echo === Npc spawns ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.NpcSpawnsTests
if errorlevel 1 set FAILED=1

REM Ground items live in data\items\spawns, two folders up from the toml root.
REM Only read, never written - and only when a cache was given, because with
REM no argument "..\..\items\spawns" would be relative to wherever this runs.
echo.
echo === Item spawns ===
set "ITEMSPAWNS="
if not "%~1"=="" if exist "%~1\..\..\items\spawns" set "ITEMSPAWNS=%~1\..\..\items\spawns"
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ItemSpawnsTests "%ITEMSPAWNS%"
if errorlevel 1 set FAILED=1

echo.
echo === Region toml ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.RegionTomlTests
if errorlevel 1 set FAILED=1

echo.
echo === Desktop shell engine ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.EngineTests
if errorlevel 1 set FAILED=1

echo.
echo === Item Manager engine (a throwaway cache and preferences) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.ItemEngineTests
if errorlevel 1 set FAILED=1

echo.
echo === Interface Editor engine (a throwaway cache and preferences) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.InterfaceEngineTests
if errorlevel 1 set FAILED=1

echo.
echo === Login Screen Editor engine (a throwaway cache, client jar and preferences) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.LoginEngineTests
if errorlevel 1 set FAILED=1

echo.
echo === Browser engine (a throwaway cache and preferences) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.BrowserEngineTests
if errorlevel 1 set FAILED=1

echo.
echo === World Editor engine (a throwaway cache, spawns and preferences) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.WorldEngineTests
if errorlevel 1 set FAILED=1

echo.
echo === Usage count (a stand-in server, a throwaway preferences node) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.UsageCountTests
if errorlevel 1 set FAILED=1

echo.
echo === The old sign-in is forgotten (a throwaway preferences node and file) ===
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.RetiredSignInTests
if errorlevel 1 set FAILED=1

echo.
echo === Textures and inventory icons ===
java -cp "out;..\lib\*" com.ucm.test.TextureTests %*
if errorlevel 1 set FAILED=1

echo.
if "%FAILED%"=="1" (
  echo SOME SUITES FAILED
  exit /b 1
)
echo All suites passed.
exit /b 0
