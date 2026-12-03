using Notein_win.Models;

namespace Notein_win.ViewModels;

public sealed partial class MainViewModel
{
    public ChromeAppearance ChromeAppearance => (_preferences.ChromeAppearance ?? new()).Normalize();
    public event Action? ChromeAppearanceChanged;

    public void SetChromeAppearance(ChromeAppearance value)
    {
        _preferences.ChromeAppearance = value.Normalize();
        _preferencesStore.Save(_preferences);
        OnPropertyChanged(nameof(ChromeAppearance));
        ChromeAppearanceChanged?.Invoke();
    }

    public void CollapseFileTree()
    {
        foreach (var notebook in _library.Notebooks)
        {
            notebook.Expanded = false;
            foreach (var section in notebook.FlattenAllSections()) section.Expanded = false;
        }
        SaveSettings();
        RefreshNavigation();
    }
}
