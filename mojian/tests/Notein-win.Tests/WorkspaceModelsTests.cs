using Notein_win.Models;
using Xunit;

namespace Notein_win.Tests;

public class WorkspaceModelsTests
{
    private static NotebookWorkspace NestedWorkspace()
    {
        var engine = new SectionNode("section-engine", "笔迹引擎", new[] { new NotePage("page-engine", "压感曲线") });
        var compatibility = new SectionNode("section-compat", "跨端兼容", new[] { new NotePage("page-format", "格式研究") }, new[] { engine });
        var product = new SectionNode("section-product", "产品设计", new[] { new NotePage("page-ui", "界面"), new NotePage("page-input", "交互") }, new[] { compatibility });
        return new NotebookWorkspace("notebook", "墨笺", new[] { product });
    }

    [Fact]
    public void UnifiedFolderPaths_IncludeEveryDepthWithoutAnExtraRootAdapter()
    {
        var library = new NotebookLibrary([NestedWorkspace()]);
        Assert.Equal(new[] { "墨笺", "墨笺 / 产品设计", "墨笺 / 产品设计 / 跨端兼容", "墨笺 / 产品设计 / 跨端兼容 / 笔迹引擎" },
            library.Folders().Select(folder => folder.Path));
    }

    [Fact]
    public void FolderPages_ReturnOnlyDirectPages()
    {
        var product = new NotebookLibrary([NestedWorkspace()]).FindFolder("section-product")!;
        Assert.Equal(new[] { "page-ui", "page-input" }, product.Pages.Select(page => page.Id));
    }

    [Fact]
    public void FolderSubtree_IncludesChildFoldersAndTheirPages()
    {
        var product = new NotebookLibrary([NestedWorkspace()]).FindFolder("section-product")!;
        var compatibility = Assert.Single(product.Children);
        Assert.Equal("跨端兼容", compatibility.Title);
        Assert.Equal("笔迹引擎", Assert.Single(compatibility.Children).Title);
        Assert.Equal(new[] { "界面", "交互", "格式研究", "压感曲线" }, product.AllPages().Select(page => page.Title));
    }

    [Fact]
    public void Breadcrumb_ReturnsCorrectHierarchyPath()
    {
        var breadcrumb = NestedWorkspace().Breadcrumb("section-engine");
        Assert.Equal(new[] { "产品设计", "跨端兼容", "笔迹引擎" }, breadcrumb.Select(section => section.Title));
    }

    [Fact]
    public void AddingChildToExplicitFolder_DoesNotMoveEditorFocus()
    {
        var workspace = NestedWorkspace();
        var library = new NotebookLibrary([workspace]);
        Assert.True(workspace.SelectPage("section-engine", "page-engine"));
        var id = library.AddFolder("子目录", "section-product");
        Assert.NotNull(id);
        Assert.Contains(workspace.FindSection("section-product")!.Children, child => child.Id == id);
        Assert.Equal("section-engine", workspace.FocusedSectionId);
        Assert.Equal("page-engine", workspace.SelectedPageId);
    }

    [Fact]
    public void RootWithoutDirectPages_StillIncludesDescendantsInSubtree()
    {
        var root = new NotebookLibrary([NestedWorkspace()]).FindFolder("notebook")!;
        Assert.Empty(root.Pages);
        Assert.Contains(root.AllPages(), page => page.Id == "page-engine");
    }

    [Fact]
    public void SectionCopyAndMerge_PreserveHierarchyAndSelectedPageOwner()
    {
        var workspace = NestedWorkspace();
        var target = workspace.AddSection("目标");

        var copy = workspace.CopySectionToParent("section-compat", target.Id, out var copiedPages);
        Assert.NotNull(copy);
        Assert.Equal("格式研究 - 副本", Assert.Single(copy!.Pages).Title);
        Assert.True(copiedPages.ContainsKey("page-format"));
        Assert.Equal("笔迹引擎 - 副本", Assert.Single(copy.Children).Title);

        Assert.True(workspace.SelectPage("section-product", "page-ui"));
        Assert.True(workspace.MergeSectionInto("section-product", target.Id));
        Assert.Equal(target.Id, workspace.SelectedPageSectionId);
        Assert.Contains(target.Pages, page => page.Id == "page-ui");
        Assert.Null(workspace.FindSection("section-product"));
    }

    [Fact]
    public void PageMoveCopyAndDelete_UpdateOrderAndSelection()
    {
        var workspace = NestedWorkspace();
        var target = workspace.AddSection("目标");

        var copy = workspace.CopyPage("section-product", "page-ui", target.Id);
        Assert.NotNull(copy);
        Assert.Equal(target.Id, workspace.SelectedPageSectionId);
        Assert.Equal(copy!.Id, workspace.SelectedPageId);

        Assert.True(workspace.MovePageAdjacent("section-product", "page-input", target.Id, copy.Id, after: false));
        Assert.Equal(new[] { "page-input", copy.Id }, target.Pages.Select(page => page.Id));
        Assert.NotNull(workspace.DeletePage(target.Id, copy.Id));
        Assert.DoesNotContain(target.Pages, page => page.Id == copy.Id);
    }
}
