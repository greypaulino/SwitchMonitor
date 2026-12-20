using System.Windows;
using System.Windows.Interop;
using Windows.Security.Credentials.UI;

namespace SwitchMonitor.App.Services;

/// <summary>Asks the person at this computer to prove it is them (Windows Hello: PIN, finger, face) before a phone's screen is opened.</summary>
public static class WindowsHello
{
    private static bool asking;

    /// <summary>Null when confirmed; otherwise why not, for the person to read.</summary>
    public static async Task<string?> ConfirmAsync(string message)
    {
        if (asking) return "Windows Hello is already asking.";
        asking = true;
        // The question needs a window of this program to sit on; the tray menu has none that lasts.
        var owner = new Window { Width = 1, Height = 1, WindowStyle = WindowStyle.None, ShowInTaskbar = false, AllowsTransparency = true, Opacity = 0, Topmost = true, WindowStartupLocation = WindowStartupLocation.CenterScreen };
        try
        {
            if (await UserConsentVerifier.CheckAvailabilityAsync() != UserConsentVerifierAvailability.Available)
                return "Set up Windows Hello (a PIN is enough) in Windows Settings to open a phone's screen.";
            owner.Show();
            owner.Activate();
            var result = await UserConsentVerifierInterop.RequestVerificationForWindowAsync(new WindowInteropHelper(owner).Handle, message);
            return result == UserConsentVerificationResult.Verified ? null : "Not confirmed with Windows Hello.";
        }
        catch (Exception ex) when (ex is System.Runtime.InteropServices.COMException or InvalidOperationException) { return "Windows Hello is not working on this computer."; }
        finally { owner.Close(); asking = false; }
    }
}
