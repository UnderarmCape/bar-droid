-- tools/mouse-phone-test.ps1's eye on the camera: where it is, twice a second, in the game's log
function widget:GetInfo()
	return { name = "Mouse test camera", desc = "the camera's place in the log", layer = 0, enabled = true }
end

local since = 0

function widget:Update(dt)
	since = since + dt
	if since < 0.5 then return end
	since = 0
	local x, y, z = Spring.GetCameraPosition()
	Spring.Echo(string.format("[mousecam] %d %d %d", x, y, z))
end
