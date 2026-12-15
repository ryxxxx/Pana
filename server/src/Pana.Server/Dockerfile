FROM mcr.microsoft.com/dotnet/sdk:10.0 AS build
WORKDIR /src

COPY src/Pana.Contracts/Pana.Contracts.csproj src/Pana.Contracts/
COPY src/Pana.Server/Pana.Server.csproj src/Pana.Server/
RUN dotnet restore src/Pana.Server/Pana.Server.csproj

COPY src/Pana.Contracts/ src/Pana.Contracts/
COPY src/Pana.Server/ src/Pana.Server/
RUN dotnet publish src/Pana.Server/Pana.Server.csproj -c Release -o /app/publish /p:UseAppHost=false

FROM mcr.microsoft.com/dotnet/aspnet:10.0 AS runtime
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY --from=build /app/publish .

ENV ASPNETCORE_URLS=http://+:8080
EXPOSE 8080

ENTRYPOINT ["dotnet", "Pana.Server.dll"]
