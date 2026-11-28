using System.Text.Json;
using CoworkUser.Http;
using CoworkUser.Users;

namespace CoworkUser.Tests;

public class AccountsPolicyTests
{
    static JsonElement Json(string json) => JsonDocument.Parse(json).RootElement;

    [Theory]
    [InlineData(null, null, "Create")]
    [InlineData(null, 7L, "LinkGitHub")]
    [InlineData(9L, null, "LinkDataGsm")]
    [InlineData(7L, 7L, "SignIn")]
    [InlineData(9L, 7L, "Conflict")]
    public void School_login_uses_only_verified_provider_bindings(long? github, long? dataGsm, string action) =>
        Assert.Equal(action, Accounts.ResolveSchoolLogin(github, dataGsm).ToString());

    [Fact]
    public void Login_claims_only_change_for_a_newer_command()
    {
        var last = DateTime.UnixEpoch.AddHours(1);
        Assert.True(Accounts.CanApplyLoginCommand(null, last));
        Assert.False(Accounts.CanApplyLoginCommand(last, last.AddSeconds(-1)));
        Assert.False(Accounts.CanApplyLoginCommand(last, last));
        Assert.True(Accounts.CanApplyLoginCommand(last, last.AddSeconds(1)));
    }

    [Fact]
    public void ParseIntCsv_keeps_only_positive_integers()
    {
        Assert.Equal([1, 2, 3], Accounts.ParseIntCsv("1,2,3"));
        Assert.Equal([1, 2, 3], Accounts.ParseIntCsv(" 1 , 2 ,3 "));
        Assert.Equal([1, 2], Accounts.ParseIntCsv("1,,2,"));
        Assert.Equal([1, 2], Accounts.ParseIntCsv("1,0,-5,2"));
        Assert.Equal([1, 2], Accounts.ParseIntCsv("1,abc,2,1.5,3x"));
        Assert.Empty(Accounts.ParseIntCsv(""));
        Assert.Empty(Accounts.ParseIntCsv(",,,"));
        Assert.Equal([1, 1, 1], Accounts.ParseIntCsv("1,1,1"));
    }

    [Fact]
    public void ParseIntCsv_does_not_parse_tokens_beyond_the_limit()
    {
        var result = Accounts.ParseIntCsv(string.Join(",", Enumerable.Range(1, 1002)));
        Assert.Equal(Enumerable.Range(1, 1000).Select(i => (long)i), result);
    }

    [Fact]
    public void Profile_patch_keeps_omitted_fields_absent_and_explicit_null()
    {
        var patch = Accounts.ParseProfilePatch(Json("""{"nickname": null, "name": "김코워크"}"""));
        Assert.Equal(["nickname"], patch.Profile.Keys);
        Assert.Equal(JsonValueKind.Null, patch.Profile["nickname"].ValueKind);
        Assert.Equal(["name"], patch.Account.Keys);
        Assert.Null(patch.Roles);
    }

    [Fact]
    public void Profile_patch_accepts_only_the_stored_github_id()
    {
        Assert.Null(Accounts.ParseProfilePatch(Json("""{"name": "김코워크"}""")).Github);
        var patch = Accounts.ParseProfilePatch(Json("""{"name": "김코워크", "github_id": "octo"}"""));
        Assert.Equal(["name"], patch.Account.Keys);
        Assert.Equal("octo", patch.Github!.Value.GetString());

        Accounts.EnsureGithubUnchanged(null, "octo");
        Accounts.EnsureGithubUnchanged(Json("\"octo\""), "octo");
        Accounts.EnsureGithubUnchanged(Json("null"), null);
        Accounts.EnsureGithubUnchanged(Json("\"  \""), null);
        Assert.Equal("github_id는 수정할 수 없습니다.", Assert.Throws<ApiError>(() => Accounts.EnsureGithubUnchanged(Json("\"other\""), "octo")).Message);
        Assert.Equal(400, Assert.Throws<ApiError>(() => Accounts.EnsureGithubUnchanged(Json("null"), "octo")).Status);
        Assert.Equal(400, Assert.Throws<ApiError>(() => Accounts.EnsureGithubUnchanged(Json("\"octo\""), null)).Status);
        Assert.Equal(400, Assert.Throws<ApiError>(() => Accounts.EnsureGithubUnchanged(Json("1"), null)).Status);
    }

    [Fact]
    public void Profile_patch_keeps_an_omitted_banner_color_absent()
    {
        Assert.Null(Accounts.ParseProfilePatch(Json("""{"name": "김코워크"}""")).BannerColor);
        Assert.Equal(JsonValueKind.Null, Accounts.ParseProfilePatch(Json("""{"banner_color": null}""")).BannerColor!.Value.ValueKind);
        var patch = Accounts.ParseProfilePatch(Json("""{"banner_color": "BLUE"}"""));
        Assert.Equal("BLUE", patch.BannerColor!.Value.GetString());
        Assert.Empty(patch.Profile);
    }

    [Fact]
    public void Banner_color_accepts_only_preset_keys_and_null()
    {
        foreach (var key in new[] { "RED", "BLUE", "GREEN", "AMBER", "PURPLE", "NEUTRAL" })
        {
            var valid = new FieldErrors();
            Assert.Equal(key, Accounts.CastBannerColor(Json($"\"{key}\""), valid));
            Assert.False(valid.Any);
        }

        var reset = new FieldErrors();
        Assert.Null(Accounts.CastBannerColor(Json("null"), reset));
        Assert.False(reset.Any);

        foreach (var invalid in new[] { "\"blue\"", "\" BLUE\"", "\"\"", "\"PINK\"", "1", "true", "[\"RED\"]" })
        {
            var errors = new FieldErrors();
            Accounts.CastBannerColor(Json(invalid), errors);
            Assert.Equal("banner_color should be one of RED, BLUE, GREEN, AMBER, PURPLE, NEUTRAL", Assert.Throws<FieldErrors>(errors.ThrowIfAny).Message);
        }
    }

    [Fact]
    public void Profile_patch_roles_are_trimmed_deduplicated_and_sorted()
    {
        Assert.Empty(Accounts.ParseProfilePatch(Json("""{"roles": []}""")).Roles!);
        Assert.Equal(["ADMIN", "MEMBER"], Accounts.ParseProfilePatch(Json("""{"roles": [" MEMBER", "ADMIN", "MEMBER ", " "]}""")).Roles);
        Assert.Equal("roles는 배열이어야 합니다.", Assert.Throws<ApiError>(() => Accounts.ParseProfilePatch(Json("""{"roles": null}"""))).Message);
        Assert.Equal("roles는 배열이어야 합니다.", Assert.Throws<ApiError>(() => Accounts.ParseProfilePatch(Json("""{"roles": "ADMIN"}"""))).Message);
        Assert.Equal("roles의 각 값은 문자열이어야 합니다.", Assert.Throws<ApiError>(() => Accounts.ParseProfilePatch(Json("""{"roles": ["ADMIN", 1]}"""))).Message);
    }

    [Fact]
    public void Blank_strings_cast_to_null_and_non_strings_are_invalid()
    {
        Assert.True(Accounts.TryCastString(Json("\"  \""), out var blank));
        Assert.Null(blank);
        Assert.True(Accounts.TryCastString(Json("\" kim \""), out var text));
        Assert.Equal(" kim ", text);
        Assert.False(Accounts.TryCastString(Json("1"), out _));
    }

    [Fact]
    public void Custom_status_change_marks_only_requested_fields_and_validates_lengths()
    {
        var attrs = Json("""{"custom_status": "DO_NOT_DISTURB", "expiresAt": "2026-08-26T18:00:00.123+09:00"}""");
        var change = Accounts.CustomStatusChange(attrs, attrs.GetProperty("custom_status"));
        Assert.Equal("DO_NOT_DISTURB", change.CustomStatus);
        Assert.False(change.MessageGiven);
        Assert.True(change.ExpiresAtGiven);
        Assert.Equal(new DateTime(2026, 8, 26, 9, 0, 0, DateTimeKind.Utc), change.StatusExpiresAt);

        var cleared = Json("""{"custom_status": "ONLINE", "message": null, "expiresAt": null}""");
        var clearedChange = Accounts.CustomStatusChange(cleared, cleared.GetProperty("custom_status"));
        Assert.True(clearedChange.MessageGiven);
        Assert.Null(clearedChange.StatusMessage);
        Assert.True(clearedChange.ExpiresAtGiven);
        Assert.Null(clearedChange.StatusExpiresAt);

        var tooLong = Json($$"""{"custom_status": "{{new string('a', 31)}}", "message": "{{new string('가', 101)}}"}""");
        var error = Assert.Throws<FieldErrors>(() => Accounts.CustomStatusChange(tooLong, tooLong.GetProperty("custom_status")));
        Assert.Equal("custom_status should be at most 30 character(s); status_message should be at most 100 character(s)", error.Message);

        var blank = Json("""{"custom_status": ""}""");
        Assert.Equal("custom_status can't be blank",
            Assert.Throws<FieldErrors>(() => Accounts.CustomStatusChange(blank, blank.GetProperty("custom_status"))).Message);
    }

    [Fact]
    public void Search_filters_accept_only_presence_enum_and_bounded_custom_status()
    {
        Accounts.ValidateSearchFilters(new Dictionary<string, string>());
        Accounts.ValidateSearchFilters(new Dictionary<string, string> { ["status"] = "online" });
        Accounts.ValidateSearchFilters(new Dictionary<string, string> { ["custom_status"] = new string('a', 30) });
        Assert.Contains("offline", Assert.Throws<ApiError>(() => Accounts.ValidateSearchFilters(new Dictionary<string, string> { ["status"] = "away" })).Message);
        Assert.Contains("30", Assert.Throws<ApiError>(() => Accounts.ValidateSearchFilters(new Dictionary<string, string> { ["custom_status"] = new string('a', 31) })).Message);
    }

    [Fact]
    public async Task Team_search_is_scoped_to_active_members()
    {
        Task<IReadOnlyList<long>> Members(long team, long requester) =>
            Task.FromResult<IReadOnlyList<long>>(team == 11 && requester == 7 ? [7, 9] : []);

        Assert.Null(await Accounts.AuthorizeTeamSearchAsync(7, new Dictionary<string, string> { ["q"] = "kim" }, Members));
        Assert.Equal([7, 9], await Accounts.AuthorizeTeamSearchAsync(7, new Dictionary<string, string> { ["teamId"] = "11" }, Members));
        Assert.Equal(403, (await Assert.ThrowsAsync<ApiError>(() => Accounts.AuthorizeTeamSearchAsync(8, new Dictionary<string, string> { ["teamId"] = "11" }, Members))).Status);
        Assert.Equal(400, (await Assert.ThrowsAsync<ApiError>(() => Accounts.AuthorizeTeamSearchAsync(7, new Dictionary<string, string> { ["teamId"] = "x" }, Members))).Status);
        Assert.Equal(503, (await Assert.ThrowsAsync<ApiError>(() => Accounts.AuthorizeTeamSearchAsync(7, new Dictionary<string, string> { ["teamId"] = "11" },
            (_, _) => throw new InvalidOperationException("database unavailable")))).Status);
    }

    [Fact]
    public void Search_terms_are_trimmed_and_like_wildcards_escaped()
    {
        Assert.Equal("김코워크", Accounts.NormalizeSearchTerm("  김코워크  "));
        Assert.Null(Accounts.NormalizeSearchTerm("\t\n"));
        Assert.Null(Accounts.NormalizeSearchTerm(null));
        Assert.Equal("kim", Accounts.SearchTerm("  ", "kim"));
        Assert.Equal("%kim%", Accounts.LikePattern("kim"));
        Assert.Equal(@"%100\%%", Accounts.LikePattern("100%"));
        Assert.Equal(@"%a\_b%", Accounts.LikePattern("a_b"));
        Assert.Equal(@"%a\\b%", Accounts.LikePattern(@"a\b"));
        Assert.Equal(@"%\\\%%", Accounts.LikePattern(@"\%"));
    }

    [Fact]
    public void Student_events_apply_only_when_newer()
    {
        var current = new DateTime(2026, 5, 1, 0, 0, 0, DateTimeKind.Utc);
        Assert.True(Accounts.StudentEventNewer(null, current));
        Assert.True(Accounts.StudentEventNewer(current, current.AddTicks(10)));
        Assert.False(Accounts.StudentEventNewer(current, current));
        Assert.False(Accounts.StudentEventNewer(current, current.AddSeconds(-1)));
    }

    // Replays the datagsm_updated_at rule: the link and each event apply only when newer than the last applied time.
    static List<string> AppliedStudentWrites(DateTime? before, params (string Name, DateTime At)[] writes)
    {
        var applied = new List<string>();
        foreach (var (name, at) in writes)
        {
            if (!Accounts.StudentEventNewer(before, at)) continue;
            before = at;
            applied.Add(name);
        }
        return applied;
    }

    [Fact]
    public void Linked_student_keeps_the_latest_information_against_duplicate_and_late_events()
    {
        var linkedAt = new DateTime(2026, 11, 1, 0, 0, 0, DateTimeKind.Utc);
        // New link: the student row starts at the link time.
        Assert.Equal(["link", "major changed"], AppliedStudentWrites(null,
            ("link", linkedAt), ("late event", linkedAt.AddMinutes(-1)), ("major changed", linkedAt.AddMinutes(1)),
            ("duplicate", linkedAt.AddMinutes(1)), ("earlier event", linkedAt.AddSeconds(30))));
        // Existing DataGSM account: an event applied before the GitHub link is kept when it is newer than the link.
        Assert.Equal(["number changed"], AppliedStudentWrites(linkedAt.AddMinutes(2),
            ("link", linkedAt), ("late event", linkedAt.AddMinutes(1)), ("number changed", linkedAt.AddMinutes(3))));
        Assert.Equal(["link", "number changed"], AppliedStudentWrites(linkedAt.AddMinutes(-2),
            ("link", linkedAt), ("late event", linkedAt.AddMinutes(-1)), ("number changed", linkedAt.AddMinutes(3))));
    }

    [Fact]
    public void Student_number_pads_the_number_in_class()
    {
        Assert.Equal("2105", Accounts.StudentNumber(2, 1, 5));
        Assert.Null(Accounts.StudentNumber(2, null, 5));
    }

    [Fact]
    public void CastStrings_rejects_values_over_column_length()
    {
        var errors = new FieldErrors();
        var fields = new Dictionary<string, JsonElement>
        {
            ["nickname"] = Json($"\"{new string('a', 51)}\""),
            ["description"] = Json($"\"{new string('a', 500)}\""),
        };
        var cast = Accounts.CastStrings(fields, errors);
        Assert.True(errors.Any);
        Assert.Contains("nickname should be at most 50 character(s)", errors.Message);
        Assert.DoesNotContain("description", errors.Message);
        Assert.False(cast.ContainsKey("nickname"));
    }

    [Fact]
    public void TextLength_counts_code_points_not_graphemes()
    {
        var zwjEmoji = "\U0001F468\u200D\U0001F4BB";
        Assert.Equal(3, Accounts.TextLength(zwjEmoji));
        Assert.Equal(33, Accounts.TextLength(string.Concat(Enumerable.Repeat(zwjEmoji, 11))));
    }
}
