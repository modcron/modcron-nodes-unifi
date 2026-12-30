# Why an answer over 60 MB is refused

The parser's working copy of a long text is not counted in the node's working memory, so a single very large answer can end the server.

Measured on a 512 MB server with no other work, answers that are one long text, with the Airtable plugin (which reads an answer with the same plugin kit code), not with UniFi:

- up to 75 MB was delivered 3 of 3;
- 95 MB ended the server.

The limit is 60 MB to leave room for other work. With UniFi Call on the same size of server, an answer of exactly 60 MB was delivered, and 60 MB and 1 byte, and 95 MB, were refused.
