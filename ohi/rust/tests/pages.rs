use ohi::ohi_release_page;

#[test]
fn links_a_release_page_on_ohi_dev() {
    assert_eq!(ohi_release_page(&("w3c", "sosa", "2017")), "https://ohi.dev/o/w3c/sosa@2017");
}

#[test]
fn encodes_each_part_of_the_path() {
    assert_eq!(
        ohi_release_page(&("a b", "x/y@z", "1.0+amendment.1 é")),
        "https://ohi.dev/o/a%20b/x%2Fy%40z@1.0%2Bamendment.1%20%C3%A9"
    );
}

#[test]
fn leaves_the_same_characters_as_javascript() {
    assert_eq!(ohi_release_page(&("-_.!~*'()", "n", "v")), "https://ohi.dev/o/-_.!~*'()/n@v");
}
