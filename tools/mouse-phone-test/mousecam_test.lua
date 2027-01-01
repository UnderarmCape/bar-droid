-- tools/mouse-phone-test.ps1's eye in the game: twice a second in the game's log where the camera is, and how large BAR's
-- interface is (the screen, its scale, the top bar, the minimap)
function widget:GetInfo()
	return { name = "Mouse test camera", desc = "the camera's place in the log", layer = 0, enabled = true }
end

local since = 0

function widget:Update(dt)
	since = since + dt
	if since < 0.5 then return end
	since = 0
	local x, y, z = Spring.GetCameraPosition()
	Spring.Echo(string.format("[mousecam] %d %d %d ->", x, y, z))
	local w, h = Spring.GetViewGeometry()
	local bar = WG.topbar and WG.topbar.GetPosition and WG.topbar.GetPosition() or {}
	local map = WG.minimap and WG.minimap.getHeight and WG.minimap.getHeight() or 0
	Spring.Echo(string.format("[mouseui] %dx%d scale %.2f top bar %d %d %d %d minimap %d ->", w, h,
		Spring.GetConfigFloat("ui_scale", 1) or 1, bar[1] or 0, bar[2] or 0, bar[3] or 0, bar[4] or 0, map))
	Spring.Echo(string.format("[mouseset] edges %d %d double click %d camera lock %d ->", Spring.GetConfigInt("WindowedEdgeMove", 1),
		Spring.GetConfigInt("FullscreenEdgeMove", 1), Spring.GetConfigInt("DoubleClickTime", 200), Spring.GetConfigInt("CamSpringLockCardinalDirections", 1)))
end
